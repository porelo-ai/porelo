package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.HeldStandIns;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.gate.review.Body;
import org.fuin.porelo.gate.review.Compared;
import org.fuin.porelo.gate.review.Direction;
import org.fuin.porelo.gate.review.ForgeAccount;
import org.fuin.porelo.gate.review.Held;
import org.fuin.porelo.gate.review.HeldState;
import org.fuin.porelo.gate.review.HoldJournal;
import org.fuin.porelo.gate.review.Kept;
import org.fuin.porelo.gate.review.LineAnchor;
import org.fuin.porelo.gate.review.Origin;
import org.fuin.porelo.gate.review.Pinned;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.Push;
import org.fuin.porelo.gate.review.ReviewComment;
import org.fuin.porelo.gate.review.Run;
import org.fuin.porelo.gate.review.Side;
import org.fuin.porelo.testing.DaemonClient;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** HeldItemFile over the daemon's socket, its commits in a real repository. */
class HeldItemFileTest {

    private static final String PATH = "src/Shop.java";

    @TempDir Path dir;

    private final HeldStandIns.Holds holds = new HeldStandIns.Holds();

    private GateMethods.Mirrors mirrors = held -> dir.resolve("mirror").resolve(".git");

    private @Nullable TestServer server;

    private @Nullable DaemonClient client;

    private String base = "";

    private String head = "";

    @BeforeEach
    void commits() throws Exception {
        Files.createDirectories(dir.resolve("mirror"));
        git("init", "-q", "--initial-branch=main");
        base = commit("before\n".getBytes(StandardCharsets.UTF_8));
        head = commit(new byte[] {'n', (byte) 0xe4, '\n'});
    }

    @AfterEach
    void close() throws Exception {
        if (client != null) {
            client.close();
        }
        if (server != null) {
            server.close();
        }
    }

    // Harm: the owner decides on a comment against another change than the one it was written on.
    @Test
    void aHeldCommentsFileIsAnsweredAsItsRunSawItAfterALaterRunAndMovedBranches() throws Exception {
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));
        final Held held = hold(journal, base);
        final String task = held.task();
        final String later = commit("later\n".getBytes(StandardCharsets.UTF_8));
        journal.decide(
                task, held.id(), held.digest(), org.fuin.porelo.gate.review.Decision.RELEASE);
        journal.sending(task, held.id());
        journal.mark(
                task,
                held.id(),
                new org.fuin.porelo.gate.review.WriteOutcome.OutcomeUnknown(),
                java.time.Instant.now());
        journal.startRun(task, held.place());
        assertThat(later).isNotEqualTo(head);
        serving(GateParts.files(dir, journal, mirrors));

        assertThat(asked(task, held.id()).fields())
                .isEqualTo(
                        Map.of(
                                "commit",
                                head,
                                "base",
                                base,
                                "old",
                                Map.of(
                                        "content",
                                        base64("before\n".getBytes(StandardCharsets.UTF_8))),
                                "new",
                                Map.of("content", base64(new byte[] {'n', (byte) 0xe4, '\n'}))));
    }

    @Test
    void aSideWithNoFileIsLeftOutAndAWithheldOneSaysWhy() throws Exception {
        git("rm", "-q", PATH);
        git("commit", "-q", "-m", "removed");
        final String removed = rev();
        final byte[] large = new byte[1024 * 1024 + 1];
        Arrays.fill(large, (byte) 'x');
        final String tooLarge = commit(large);
        Files.delete(dir.resolve("mirror").resolve(PATH));
        Files.createSymbolicLink(dir.resolve("mirror").resolve(PATH), Path.of("elsewhere"));
        git("add", PATH);
        git("commit", "-q", "-m", "linked");
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));
        head = removed;
        final Held gone = hold(journal, null);
        head = rev();
        final Held withheld = hold(journal, tooLarge);
        serving(GateParts.files(dir, journal, mirrors));

        assertThat(asked(gone.task(), gone.id()).fields()).isEqualTo(Map.of("commit", removed));
        assertThat(asked(withheld.task(), withheld.id()).fields())
                .isEqualTo(
                        Map.of(
                                "commit",
                                head,
                                "base",
                                tooLarge,
                                "old",
                                Map.of("withheld", "tooLarge"),
                                "new",
                                Map.of("withheld", "notARegularFile")));
    }

    @Test
    void twoFilesOfTheMostASideMayHaveFitOneAnswer() throws Exception {
        final byte[] most = new byte[1024 * 1024];
        Arrays.fill(most, (byte) 0xff);
        base = commit(most);
        most[0] = 0;
        head = commit(most);
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));
        final Held held = hold(journal, base);
        serving(GateParts.files(dir, journal, mirrors));

        final Outcome answer = asked(held.task(), held.id());

        assertThat(answer.error()).isNull();
        assertThat(answer.fields().get("new")).isEqualTo(Map.of("content", base64(most)));
        assertThat(answer.fields()).containsKey("old");
    }

    // Harm: one commit that is gone hides the side of the file that can still be shown.
    @Test
    void aCommitThatIsGoneOrNotKnownIsSaidForItsSideAlone() throws Exception {
        final String gone = "c".repeat(40);
        final Map<String, Object> before =
                Map.of("content", base64("before\n".getBytes(StandardCharsets.UTF_8)));
        final Map<String, Object> after =
                Map.of("content", base64(new byte[] {'n', (byte) 0xe4, '\n'}));
        final Map<String, Object> commitGone = Map.of("withheld", "commitGone");
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));
        final Held withoutBase = hold(journal, gone);
        final Held unknown = withoutBase.comparedWith(null);
        // The stand-in's commit is in no repository.
        final Held withoutCommit =
                HeldStandIns.outgoing("shop-1", "h-1", "why", 1).comparedWith(new Compared(base));
        serving(GateParts.files(dir, holds.with(withoutBase, withoutCommit), mirrors));

        assertThat(asked("shop-1", withoutBase.id()).fields())
                .isEqualTo(Map.of("commit", head, "base", gone, "old", commitGone, "new", after));
        assertThat(asked("shop-1", "h-1").fields())
                .isEqualTo(
                        Map.of(
                                "commit",
                                withoutCommit.commit(),
                                "base",
                                base,
                                "old",
                                before,
                                "new",
                                commitGone));

        holds.with(unknown);

        assertThat(asked("shop-1", unknown.id()).fields())
                .as("held before a base was kept")
                .isEqualTo(Map.of("commit", head, "old", commitGone, "new", after));
    }

    // Harm: the lines of an outdated comment are shown in a file they were not written on.
    @Test
    void anOutdatedCommentsFileIsReadAtTheCommitItWasWrittenAgainst() throws Exception {
        final ReviewComment comment =
                new ReviewComment(new LineAnchor(PATH, Side.NEW, 1, 1), new Body("why"), null);
        final Kept received =
                new Kept(
                        "9001",
                        "9001",
                        Origin.of(new ForgeAccount("forge.example", "583231", "octocat")),
                        comment,
                        java.time.Instant.ofEpochSecond(1_700_000_000L),
                        base);
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));
        final Run run = run(journal, base);
        final Held held =
                journal.hold(run, "shop-1", Direction.INCOMING, comment, received, "a rule");
        serving(GateParts.files(dir, journal, mirrors));

        assertThat(asked("shop-1", held.id()).fields())
                .isEqualTo(
                        Map.of(
                                "commit",
                                base,
                                "old",
                                Map.of("withheld", "commitGone"),
                                "new",
                                Map.of(
                                        "content",
                                        base64("before\n".getBytes(StandardCharsets.UTF_8)))));
    }

    // Harm: a review of another repository's push finds none of its commits.
    @Test
    void aWaitingPushsMirrorIsItsOwnRepositorysWhateverRepositoryTheTaskIsOf() throws Exception {
        final PoreloContext context = GateParts.files(dir, holds, mirrors).context();
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));
        final Held other = held(journal, "shop/billing/review-1");
        final Held own = held(journal, "shop/shop/review-1");

        assertThat(ReviewParts.mirror(context, other))
                .isEqualTo(GateSupport.mirror(context, "shop", "billing"));
        assertThat(ReviewParts.mirror(context, own))
                .isEqualTo(GateSupport.mirror(context, "shop", null))
                .isNotEqualTo(ReviewParts.mirror(context, other));
    }

    @Test
    void onlyAnItemThatIsListedAndHasAFileIsAnswered() throws Exception {
        final Held comment =
                HeldStandIns.outgoing("shop-1", "h-1", "why", 1).comparedWith(new Compared(base));
        final Held reply = HeldStandIns.incoming("h-2", 2);
        holds.with(comment, reply);
        mirrors =
                held -> {
                    throw new AssertionError("nothing is read for a refused call");
                };
        serving(GateParts.files(dir, holds, mirrors));

        assertThat(asked("shop-1", "h-9"))
                .isEqualTo(new Outcome("NoSuchItem", Map.of("id", "h-9")));
        assertThat(asked("shop-7", "h-1"))
                .as("another task's item")
                .isEqualTo(new Outcome("NoSuchItem", Map.of("id", "h-1")));
        assertThat(asked(reply.task(), "h-2"))
                .isEqualTo(new Outcome("InvalidParameter", Map.of("parameter", "id")));
        assertThat(asked("no task", "h-1"))
                .isEqualTo(new Outcome("InvalidParameter", Map.of("parameter", "task")));
        holds.with(comment.in(HeldState.LAPSED, null, null));
        assertThat(asked("shop-1", "h-1")).isEqualTo(new Outcome("Lapsed", Map.of("id", "h-1")));
        for (final HeldState state :
                List.of(
                        HeldState.REFUSED,
                        HeldState.RELEASED,
                        HeldState.SENDING,
                        HeldState.DELIVERED)) {
            holds.with(comment.in(state, null, null));
            assertThat(asked("shop-1", "h-1"))
                    .as("an item " + state)
                    .isEqualTo(new Outcome("AlreadyDecided", Map.of("id", "h-1")));
        }
    }

    @Test
    void aTaskWhoseMirrorCannotBeFoundOrReadIsSaidWithoutALocalPath() throws Exception {
        final Held comment =
                HeldStandIns.outgoing("shop-1", "h-1", "why", 1).comparedWith(new Compared(base));
        holds.with(comment);
        mirrors =
                held -> {
                    if (held.task().equals("shop-1")) {
                        throw new PlaceUnreadable(
                                PlaceUnreadable.Reason.NOT_IN_PROJECT, "no task shop-1");
                    }
                    return dir.resolve("nowhere");
                };
        holds.with(
                HeldStandIns.outgoing("shop-2", "h-2", "why", 1).comparedWith(new Compared(base)));
        serving(GateParts.files(dir, holds, mirrors));

        assertThat(asked("shop-1", "h-1"))
                .isEqualTo(
                        new Outcome(
                                "PlaceUnreadable",
                                Map.of("reason", "NotInProject", "detail", "no task shop-1")));
        assertThat(asked("shop-2", "h-2").error()).isEqualTo("PlaceUnreadable");
        assertThat(asked("shop-2", "h-2").fields().toString()).doesNotContain(dir.toString());
    }

    private Held hold(final HoldJournal journal, final @Nullable String against) {
        return held(journal, run(journal, against));
    }

    private Held held(final HoldJournal journal, final String place) {
        final Run run = run(journal, base);
        return held(journal, new Run(place, run.pinned(), journal.startRun("shop-1", place)));
    }

    private static Held held(final HoldJournal journal, final Run run) {
        final ReviewComment comment =
                new ReviewComment(new LineAnchor(PATH, Side.NEW, 1, 1), new Body("why"), null);
        return journal.hold(run, "shop-1", Direction.OUTGOING, comment, null, null);
    }

    /** A run at a place of its commit's own, so none lapses what another left. */
    private Run run(final HoldJournal journal, final @Nullable String against) {
        final String place = "shop/shop/" + head;
        final Push push = new Push("shop", "shop", head, head, against, "0123456789ab");
        return new Run(place, new Pinned(push, null), journal.startRun("shop-1", place));
    }

    private void serving(final GateMethods.Parts parts) throws Exception {
        server =
                TestServer.of(
                        dir.resolve("h.sock"), contracts -> GateMethods.add(contracts, parts));
        Thread.ofVirtual().start(server);
        client = new DaemonClient(server.socket());
    }

    private record Outcome(@Nullable String error, Map<String, Object> fields) {}

    private Outcome asked(final String task, final String id) throws Exception {
        try {
            return new Outcome(
                    null,
                    java.util.Objects.requireNonNull(client)
                            .call("HeldItemFile", Map.of("task", task, "id", id)));
        } catch (final ContractException ex) {
            return new Outcome(ex.error(), new LinkedHashMap<>(ex.parameters()));
        }
    }

    private static String base64(final byte[] content) {
        return Base64.getEncoder().encodeToString(content);
    }

    private String commit(final byte[] content) throws Exception {
        final Path file = dir.resolve("mirror").resolve(PATH);
        Files.createDirectories(file.getParent());
        Files.write(file, content);
        git("add", PATH);
        git("commit", "-q", "-m", "made");
        return rev();
    }

    private String rev() throws Exception {
        return git("rev-parse", "HEAD").strip();
    }

    private String git(final String... arguments) throws Exception {
        final List<String> command =
                new ArrayList<>(List.of("git", "-C", dir.resolve("mirror").toString()));
        command.addAll(List.of(arguments));
        final ProcessBuilder builder =
                new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment()
                .putAll(
                        Map.of(
                                "GIT_AUTHOR_NAME", "Test",
                                "GIT_AUTHOR_EMAIL", "test@example.com",
                                "GIT_COMMITTER_NAME", "Test",
                                "GIT_COMMITTER_EMAIL", "test@example.com",
                                "GIT_CONFIG_GLOBAL", "/dev/null",
                                "GIT_CONFIG_NOSYSTEM", "1"));
        final Process process = builder.start();
        final String output =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(1, TimeUnit.MINUTES)).as("git ended").isTrue();
        assertThat(process.exitValue()).as("git %s", List.of(arguments)).isZero();
        return output;
    }
}
