package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.contracts.daemon.gate.ApproveAnswer;
import org.fuin.porelo.contracts.daemon.gate.ApproveRequest;
import org.fuin.porelo.contracts.daemon.gate.LandedAnswer;
import org.fuin.porelo.contracts.daemon.gate.LandedRequest;
import org.fuin.porelo.contracts.daemon.gate.RejectAnswer;
import org.fuin.porelo.contracts.daemon.gate.RejectRequest;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.review.Body;
import org.fuin.porelo.gate.review.Kept;
import org.fuin.porelo.gate.review.LineAnchor;
import org.fuin.porelo.gate.review.Origin;
import org.fuin.porelo.gate.review.OwnerAccount;
import org.fuin.porelo.gate.review.Push;
import org.fuin.porelo.gate.review.PushEnd;
import org.fuin.porelo.gate.review.PushEnds;
import org.fuin.porelo.gate.review.ReviewComment;
import org.fuin.porelo.gate.review.ReviewComments;
import org.fuin.porelo.gate.review.ReviewItem;
import org.fuin.porelo.gate.review.ReviewStore;
import org.fuin.porelo.gate.review.ReviewThread;
import org.fuin.porelo.gate.review.ReviewWriter;
import org.fuin.porelo.gate.review.Side;
import org.fuin.porelo.gate.review.ThreadState;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.GitCalls;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The daemon's {@code Reject} reads the push's review from the repository its gate is for, and
 * keeps how the push ended for its task.
 */
class GateRejectThreadsTest {

    /** The account's owner, as the daemon's own socket names its caller. */
    private static final org.fuin.porelo.contracts.http.Caller.Owner PERSON =
            new org.fuin.porelo.contracts.http.Caller.Owner("person");

    /** The {@code by} of every event-log line of a kind, oldest first. */
    private static java.util.List<Object> byOf(final Waiting waiting, final String kind)
            throws java.io.IOException {
        return java.nio.file.Files.readAllLines(waiting.context().paths().eventLog()).stream()
                .map(org.fuin.porelo.contracts.base.Json::parse)
                .filter(line -> line instanceof Map<?, ?> map && kind.equals(map.get("kind")))
                .map(line -> (Object) ((Map<?, ?>) line).get("by"))
                .toList();
    }

    private static final String RECORDED = "a".repeat(64);

    private static final Origin OWNER = Origin.of(new OwnerAccount());

    @TempDir Path dir;

    /** Runs after each git command of the context, as another writer would meanwhile. */
    private java.util.function.Consumer<Command> afterGit = command -> {};

    @Test
    void aRejectInARepositoryNotTheProjectsOwnAsksTheReviewAboutThatRepositorysPush()
            throws Exception {
        // Asked about the project's own repository, the review found none of the work's threads.
        final Waiting waiting = waiting();
        final Store store = new Store();

        final RejectAnswer reply =
                GateMethods.reject(
                        RecordOf.of(
                                RejectRequest.class,
                                Map.of(
                                        "project",
                                        "uc",
                                        "name",
                                        "t",
                                        "repository",
                                        "backend",
                                        "reviewed",
                                        waiting.head())),
                        waiting.context(),
                        store,
                        (push, threads, cursor) -> {
                            throw new IllegalStateException("no open thread to write");
                        },
                        PERSON);

        assertThat(reply.toDocument()).containsEntry("rejected", "t").containsEntry("told", true);
        // Asked for the note to the task and again for the end kept for it: each time the same
        // push.
        assertThat(store.asked)
                .isNotEmpty()
                .allSatisfy(
                        push -> {
                            assertThat(push.repository()).isEqualTo("backend");
                            assertThat(push.head()).isEqualTo(waiting.head());
                            assertThat(push.task()).isEqualTo(RECORDED);
                        });
        assertThat(git(waiting.mirror(), "for-each-ref", "refs/porelo/incoming/"))
                .as("the work was discarded")
                .doesNotContain("incoming/t");
    }

    @Test
    void aRejectThatCarriedTwoOpenThreadsIsKeptForTheTaskAsRejectedWithTheirCount()
            throws Exception {
        final Waiting waiting = waiting();
        final ReviewComments threads =
                new ReviewComments(waiting.context().paths().gate().reviewComments());
        final Push push = waiting.push();
        threads.keep(push, comment("one"), OWNER, null);
        threads.keep(push, comment("two"), OWNER, null);
        final String resolved = threads.keep(push, comment("three"), OWNER, null).thread();
        threads.state(
                push,
                resolved,
                ThreadState.RESOLVED,
                org.fuin.porelo.gate.review.Origin.of(
                        new org.fuin.porelo.gate.review.OwnerAccount()));
        final Instant before = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        GateMethods.reject(
                RecordOf.of(
                        RejectRequest.class,
                        Map.of(
                                "project",
                                "uc",
                                "name",
                                "t",
                                "repository",
                                "backend",
                                "reviewed",
                                waiting.head())),
                waiting.context(),
                threads,
                (asked, open, cursor) -> new ReviewWriter.Page("{\"runs\":[]}", null),
                PERSON);

        final PushEnd end = ends(waiting).read(RECORDED).orElseThrow();
        assertThat(end.end()).as("rejected").isEqualTo(PushEnd.End.REJECTED);
        assertThat(end.openThreads())
                .as("the two open threads the reject carried, not the resolved one")
                .isEqualTo(2);
        assertThat(end.name()).as("the push's name").isEqualTo("t");
        assertThat(end.commit()).as("the commit that waited").isEqualTo(waiting.head());
        assertThat(end.mergedCommit()).as("nothing was forwarded").isNull();
        assertThat(end.at()).as("when the reject was recorded").isBetween(before, Instant.now());
    }

    @Test
    void aRejectWithNoOpenThreadIsKeptAsRejectedWithNone() throws Exception {
        final Waiting waiting = waiting();

        GateMethods.reject(
                RecordOf.of(
                        RejectRequest.class,
                        Map.of(
                                "project",
                                "uc",
                                "name",
                                "t",
                                "repository",
                                "backend",
                                "reviewed",
                                waiting.head())),
                waiting.context(),
                new Store(),
                (push, threads, cursor) -> {
                    throw new IllegalStateException("no open thread to write");
                },
                PERSON);

        final PushEnd end = ends(waiting).read(RECORDED).orElseThrow();
        assertThat(end.end()).as("rejected").isEqualTo(PushEnd.End.REJECTED);
        assertThat(end.openThreads()).as("a reject that carried no thread").isZero();
    }

    @Test
    void aRejectWhoseEndCannotBeKeptSaysSoInItsReplyAndStillDiscardsThePush() throws Exception {
        final Waiting waiting = waiting();
        unwritableEnds(waiting);

        final RejectAnswer reply =
                GateMethods.reject(
                        RecordOf.of(
                                RejectRequest.class,
                                Map.of(
                                        "project",
                                        "uc",
                                        "name",
                                        "t",
                                        "repository",
                                        "backend",
                                        "reviewed",
                                        waiting.head())),
                        waiting.context(),
                        new Store(),
                        (push, threads, cursor) -> {
                            throw new IllegalStateException("no open thread to write");
                        },
                        PERSON);

        assertThat(reply.toDocument())
                .containsEntry("rejected", "t")
                .containsEntry("told", true)
                .extractingByKey("endUnkept", org.assertj.core.api.InstanceOfAssertFactories.STRING)
                .startsWith("discarded t, and its end could not be kept for the task");
        assertThat(git(waiting.mirror(), "for-each-ref", "refs/porelo/incoming/"))
                .as("the push was discarded all the same")
                .doesNotContain("incoming/t");
    }

    @Test
    void aPushThatCameAfterTheRejectWasReadIsNeverAnsweredAsRejected() throws Exception {
        // Answered as a reject, the person and the task would read that work nobody saw was
        // discarded.
        final Waiting waiting = waiting();
        final Path work = dir.resolve("work");
        final String[] newer = {null};
        afterGit =
                command -> {
                    if (newer[0] == null && command.arguments().contains("--format=%H%n%s")) {
                        git(
                                work,
                                "-c",
                                "user.email=t@example.com",
                                "-c",
                                "user.name=T",
                                "commit",
                                "-q",
                                "--allow-empty",
                                "-m",
                                "pushed meanwhile");
                        git(
                                work,
                                "push",
                                "-q",
                                waiting.mirror().toString(),
                                "HEAD:refs/porelo/incoming/t");
                        newer[0] = git(work, "rev-parse", "HEAD");
                    }
                };

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                GateMethods.reject(
                                        RecordOf.of(
                                                RejectRequest.class,
                                                Map.of(
                                                        "project",
                                                        "uc",
                                                        "name",
                                                        "t",
                                                        "repository",
                                                        "backend",
                                                        "reviewed",
                                                        waiting.head())),
                                        waiting.context(),
                                        new Store(),
                                        (push, threads, cursor) -> {
                                            throw new IllegalStateException(
                                                    "no open thread to write");
                                        },
                                        PERSON))
                .isInstanceOfSatisfying(
                        org.fuin.porelo.contracts.http.ContractException.class,
                        refused -> {
                            assertThat(refused.error())
                                    .as("the contract's typed error, never a reject")
                                    .isEqualTo("NewerPushWaits");
                            assertThat(refused.parameters())
                                    .isEqualTo(
                                            Map.of(
                                                    "name",
                                                    "t",
                                                    "reviewed",
                                                    waiting.head(),
                                                    "now",
                                                    java.util.Objects.requireNonNull(newer[0])));
                        });

        assertThat(newer[0]).as("the newer push really arrived").isNotNull();
        assertThat(git(waiting.mirror(), "rev-parse", "refs/porelo/incoming/t"))
                .as("the newer push waits")
                .isEqualTo(newer[0]);
        assertThat(ends(waiting).read(RECORDED)).as("no end kept for the task").isEmpty();
        assertThat(
                        !Files.exists(waiting.context().paths().eventLog())
                                || byOf(waiting, "rejected").isEmpty())
                .as("no reject in the event log")
                .isTrue();
    }

    @Test
    void aRejectWhoseReviewedCommitIsOlderThanWhatWaitsIsAnsweredAsNewerPushWaits()
            throws Exception {
        final Waiting waiting = waiting();
        final Path work = dir.resolve("work");
        git(
                work,
                "-c",
                "user.email=t@example.com",
                "-c",
                "user.name=T",
                "commit",
                "-q",
                "--allow-empty",
                "-m",
                "pushed after the review");
        git(work, "push", "-q", waiting.mirror().toString(), "HEAD:refs/porelo/incoming/t");
        final String now = git(work, "rev-parse", "HEAD");

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                GateMethods.reject(
                                        RecordOf.of(
                                                RejectRequest.class,
                                                Map.of(
                                                        "project",
                                                        "uc",
                                                        "name",
                                                        "t",
                                                        "repository",
                                                        "backend",
                                                        "reviewed",
                                                        waiting.head())),
                                        waiting.context(),
                                        new Store(),
                                        (push, threads, cursor) -> {
                                            throw new IllegalStateException(
                                                    "no open thread to write");
                                        },
                                        PERSON))
                .isInstanceOfSatisfying(
                        org.fuin.porelo.contracts.http.ContractException.class,
                        refused -> {
                            assertThat(refused.error()).isEqualTo("NewerPushWaits");
                            assertThat(refused.parameters())
                                    .isEqualTo(
                                            Map.of(
                                                    "name",
                                                    "t",
                                                    "reviewed",
                                                    waiting.head(),
                                                    "now",
                                                    now));
                        });
        assertThat(git(waiting.mirror(), "rev-parse", "refs/porelo/incoming/t"))
                .as("the newer push waits")
                .isEqualTo(now);
        assertThat(ends(waiting).read(RECORDED)).as("no end kept for the task").isEmpty();
    }

    @Test
    void aRejectWhoseEndWasKeptHasNoEndUnkeptInItsReply() throws Exception {
        final Waiting waiting = waiting();

        final RejectAnswer reply =
                GateMethods.reject(
                        RecordOf.of(
                                RejectRequest.class,
                                Map.of(
                                        "project",
                                        "uc",
                                        "name",
                                        "t",
                                        "repository",
                                        "backend",
                                        "reviewed",
                                        waiting.head())),
                        waiting.context(),
                        new Store(),
                        (push, threads, cursor) -> {
                            throw new IllegalStateException("no open thread to write");
                        },
                        PERSON);

        assertThat(reply.toDocument()).containsOnlyKeys("rejected", "told");
        assertThat(byOf(waiting, "rejected"))
                .as("the reject names its caller, by the owner's login")
                .containsExactly("person");
    }

    @Test
    void anApprovalWhoseEndCannotBeKeptSaysSoInItsReplyAndStillForwardsThePush() throws Exception {
        final Waiting waiting = waiting();
        unwritableEnds(waiting);

        final ApproveAnswer reply =
                GateMethods.approve(
                        RecordOf.of(ApproveRequest.class, approval(waiting)),
                        waiting.context(),
                        PERSON);

        assertThat(reply.toDocument())
                .containsEntry("forwarded", "t")
                .containsEntry("branch", "porelo/t")
                .extractingByKey("endUnkept", org.assertj.core.api.InstanceOfAssertFactories.STRING)
                .startsWith("forwarded t, and its end could not be kept for the task");
        assertThat(git(dir.resolve("backend.git"), "rev-parse", "refs/heads/porelo/t"))
                .as("the push was forwarded all the same")
                .isEqualTo(waiting.head());
    }

    @Test
    void anApprovalWhoseEndWasKeptHasNoEndUnkeptInItsReply() throws Exception {
        final Waiting waiting = waiting();

        final ApproveAnswer reply =
                GateMethods.approve(
                        RecordOf.of(ApproveRequest.class, approval(waiting)),
                        waiting.context(),
                        PERSON);

        assertThat(reply.toDocument()).containsOnlyKeys("forwarded", "branch");
        assertThat(byOf(waiting, "approved"))
                .as("the approval names its caller, by the owner's login")
                .containsExactly("person");
        assertThat(ends(waiting).read(RECORDED).orElseThrow().end())
                .as("the end was kept")
                .isEqualTo(PushEnd.End.APPROVED);
    }

    @Test
    void aLandingWhoseEndCannotBeKeptSaysSoInItsReplyAndStillClearsThePush() throws Exception {
        final Waiting waiting = waiting();
        landedUpstream();
        unwritableEnds(waiting);

        final LandedAnswer reply =
                GateMethods.landed(
                        RecordOf.of(
                                LandedRequest.class,
                                Map.of(
                                        "project",
                                        "uc",
                                        "repository",
                                        "backend",
                                        "name",
                                        "t",
                                        "branch",
                                        "main")),
                        waiting.context());

        assertThat(reply.toDocument())
                .containsEntry("landed", true)
                .containsEntry("commit", waiting.head())
                .containsEntry("detail", "")
                .extractingByKey("endUnkept", org.assertj.core.api.InstanceOfAssertFactories.STRING)
                .startsWith("cleared t as landed, and its end could not be kept for the task");
        assertThat(git(waiting.mirror(), "for-each-ref", "refs/porelo/incoming/"))
                .as("the push was cleared all the same")
                .doesNotContain("incoming/t");
    }

    @Test
    void aLandingWhoseEndWasKeptHasNoEndUnkeptInItsReply() throws Exception {
        final Waiting waiting = waiting();
        landedUpstream();

        final LandedAnswer reply =
                GateMethods.landed(
                        RecordOf.of(
                                LandedRequest.class,
                                Map.of(
                                        "project",
                                        "uc",
                                        "repository",
                                        "backend",
                                        "name",
                                        "t",
                                        "branch",
                                        "main")),
                        waiting.context());

        assertThat(reply.toDocument()).containsOnlyKeys("landed", "commit", "detail");
        assertThat(ends(waiting).read(RECORDED).orElseThrow().end())
                .as("the end was kept")
                .isEqualTo(PushEnd.End.LANDED);
    }

    // A file where the ends' store's directory should be: nothing can be written there.
    private static void unwritableEnds(final Waiting waiting) throws Exception {
        final Path store = waiting.context().paths().gate().reviewComments();
        Files.createDirectories(store.getParent());
        Files.writeString(store, "no directory");
    }

    private static Map<String, Object> approval(final Waiting waiting) {
        return Map.of(
                "project",
                "uc",
                "repository",
                "backend",
                "name",
                "t",
                "commit",
                waiting.head(),
                "branch",
                "porelo/t");
    }

    // The work was merged elsewhere and pushed to the upstream's main by hand.
    private void landedUpstream() {
        git(
                dir.resolve("work"),
                "push",
                "-q",
                dir.resolve("backend.git").toString(),
                "HEAD:refs/heads/main");
    }

    private static PushEnds ends(final Waiting waiting) {
        return new PushEnds(waiting.context().paths().gate().reviewComments());
    }

    private static ReviewComment comment(final String text) {
        return new ReviewComment(new LineAnchor("a.txt", Side.NEW, 1, 1), new Body(text), null);
    }

    /**
     * A push that waits at the gate of a project's second repository, from a recorded task with a
     * mailbox.
     */
    private record Waiting(PoreloContext context, Project project, Path mirror, String head) {

        Push push() {
            final org.fuin.porelo.gate.GitGate gate =
                    org.fuin.porelo.app.model.GateSupport.gate(
                            context,
                            project,
                            java.util.Objects.requireNonNull(
                                    project.repository("backend"), "backend"),
                            null,
                            null);
            return java.util.Objects.requireNonNull(
                    org.fuin.porelo.app.messaging.PersonNote.Rejected.waitingIn(
                                    context,
                                    project,
                                    java.util.Objects.requireNonNull(
                                            project.repository("backend"), "backend"),
                                    gate,
                                    "t",
                                    gate.waiting("t"))
                            .push(RECORDED),
                    "the push waits");
        }
    }

    private Waiting waiting() throws Exception {
        final Path origin = dir.resolve("backend.git");
        git(dir, "init", "-q", "--bare", "-b", "main", origin.toString());
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                repositories:
                  backend:
                    upstream: "%s"
                """
                        .formatted(origin));
        Files.createDirectories(dir.resolve("data/porelo/projects"));
        Files.writeString(dir.resolve("data/porelo/projects/uc"), file + "\n");
        final PoreloContext context = context();
        final Project project =
                org.fuin.porelo.app.model.GateSupport.project(ProjectReader.plain(), file);
        final Path mirror =
                org.fuin.porelo.app.model.GateSupport.gate(
                                context,
                                project,
                                java.util.Objects.requireNonNull(
                                        project.repository("backend"), "backend"),
                                null,
                                null)
                        .mirror();
        git(dir, "init", "-q", "--bare", "-b", "main", mirror.toString());
        final Path work = dir.resolve("work");
        git(dir, "init", "-q", "-b", "main", work.toString());
        git(
                work,
                "-c",
                "user.email=t@example.com",
                "-c",
                "user.name=T",
                "commit",
                "-q",
                "--allow-empty",
                "-m",
                "the work");
        final String head = git(work, "rev-parse", "HEAD");
        git(work, "push", "-q", mirror.toString(), "HEAD:refs/porelo/incoming/t");
        final String container = TaskRunner.of(context).containerName(project, "t");
        record(context, container);
        new Mailbox(context.paths().messaging().mailbox(container)).create();
        return new Waiting(context, project, mirror, head);
    }

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        // Git for real, so the gate reads a real mirror; nothing else runs, podman least of all.
        final FakeCommandRunner others = new FakeCommandRunner();
        final ProcessCommandRunner real = new ProcessCommandRunner();
        return new PoreloContext(
                        command -> {
                            if (!GitCalls.isGit(command)) {
                                return others.run(command);
                            }
                            final CommandResult result = real.run(command);
                            afterGit.accept(command);
                            return result;
                        },
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private static void record(final PoreloContext context, final String container)
            throws Exception {
        final Path state = context.paths().tasks().taskRecord(container);
        Sidecar.recordId(state, RECORDED);
        Files.setPosixFilePermissions(
                state, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        new Sidecar(
                        Sidecar.VERSION,
                        "uc",
                        "guarded",
                        "ruleset.nft",
                        "porelo",
                        context.paths().tasks().containerState(container).toString(),
                        "t",
                        null,
                        null,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT,
                        Sidecar.NETWORK)
                .writeTo(state.resolve("sidecar.json"));
    }

    private static String git(final Path in, final String... arguments) {
        final List<String> command = new ArrayList<>(List.of("git", "-C", in.toString()));
        command.addAll(List.of(arguments));
        final CommandResult result = new ProcessCommandRunner().run(Command.of(command));
        assertThat(result.successful())
                .as(String.join(" ", command) + ": " + result.standardError())
                .isTrue();
        return result.standardOutput().strip();
    }

    /** Holds no thread and records each push it was asked about. */
    private static final class Store implements ReviewStore {

        private final List<Push> asked = new ArrayList<>();

        @Override
        public Kept keep(
                final Push push,
                final ReviewItem item,
                final Origin origin,
                final @Nullable String id) {
            throw new UnsupportedOperationException("a reject keeps nothing");
        }

        @Override
        public List<ReviewThread> threads(final Push push) {
            asked.add(push);
            return List.of();
        }

        @Override
        public Optional<Push> recorded(
                final String project,
                final String repository,
                final String name,
                final String task) {
            return Optional.empty();
        }

        @Override
        public ReviewThread state(
                final Push push,
                final String thread,
                final ThreadState state,
                final org.fuin.porelo.gate.review.Origin by) {
            throw new UnsupportedOperationException("a reject changes no thread");
        }
    }
}
