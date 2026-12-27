package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.SignedMerging;
import org.fuin.porelo.app.kernel.AnswerSize;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.daemon.gate.MergeTooLarge;
import org.fuin.porelo.contracts.daemon.gate.SignedMergeMakeRequest;
import org.fuin.porelo.contracts.daemon.gate.SignedMergePrepareAnswer;
import org.fuin.porelo.contracts.daemon.gate.SignedMergePrepareRequest;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.IncomingMerge;
import org.fuin.porelo.gate.MergeRefused;
import org.fuin.porelo.gate.ReviewRanking;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm: a person signs a merge they were not shown whole, or is told something else than what kept
 * it from its branch.
 */
class SignedMergeMethodsTest {

    private static final String BRANCH_COMMIT = "a".repeat(40);

    private static final String COMMIT = "b".repeat(40);

    private static final String ADDRESS = "https://forge.example/shop/shop";

    private final List<SignedMerging.Asked> asked = new ArrayList<>();

    private final List<String> made = new ArrayList<>();

    private final List<String> discarded = new ArrayList<>();

    private @Nullable MergeRefused refused;

    private String diff = "+class: online\n";

    private SignedMergeMethods methods(final int most) {
        return new SignedMergeMethods(
                new SignedMergeMethods.Merges(
                        change -> {
                            asked.add(change);
                            if (refused != null) {
                                throw refused;
                            }
                            return prepared();
                        },
                        (id, commit, branchCommit, fingerprint) -> {
                            made.addAll(List.of(id, commit, branchCommit, fingerprint));
                            if (refused != null) {
                                throw refused;
                            }
                            return new SignedMerging.Made("c".repeat(40), "main");
                        },
                        discarded::add),
                most);
    }

    private SignedMerging.Prepared prepared() {
        return new SignedMerging.Prepared(
                "one",
                ADDRESS,
                new IncomingMerge.Shown(
                        "main",
                        BRANCH_COMMIT,
                        COMMIT,
                        List.of(
                                new GitGate.Made(
                                        COMMIT,
                                        "a class",
                                        "agent <a@b>",
                                        "agent <a@b>",
                                        List.of(),
                                        null)),
                        new ReviewRanking.Review(
                                List.of(
                                        new ReviewRanking.File(
                                                "project.yml",
                                                "M",
                                                1,
                                                2,
                                                3,
                                                4,
                                                ReviewRanking.Rank.DANGEROUS,
                                                "says what a task may do")),
                                diff),
                        "Merge task-1"),
                List.of(new SignedMerging.Key("ssh-ed25519 AAAA", "SHA256:x", "work key", true)));
    }

    private static SignedMergePrepareRequest request(final String bundle) {
        return SignedMergePrepareRequest.builder()
                .project("shop")
                .name("task-1")
                .commit(COMMIT)
                .bundle(bundle)
                .address(ADDRESS)
                .branch("main")
                .build();
    }

    private static SignedMergeMakeRequest make() {
        return SignedMergeMakeRequest.builder()
                .preparation("one")
                .commit(COMMIT)
                .branchCommit(BRANCH_COMMIT)
                .fingerprint("SHA256:x")
                .build();
    }

    @Test
    void thePersonIsShownEverythingTheySignAndTheirKeyAndNoOtherIsUsed() {
        final byte[] bundle = {1, 2, -3, 4};
        final SignedMergeMethods methods = methods(AnswerSize.MOST);

        final SignedMergePrepareAnswer answer =
                methods.prepare(request(Base64.getEncoder().encodeToString(bundle)));

        assertThat(asked).hasSize(1);
        assertThat(asked.getFirst().bundle()).isEqualTo(bundle);
        assertThat(asked.getFirst())
                .extracting(
                        SignedMerging.Asked::project,
                        SignedMerging.Asked::name,
                        SignedMerging.Asked::commit,
                        SignedMerging.Asked::address,
                        SignedMerging.Asked::branch)
                .containsExactly("shop", "task-1", COMMIT, ADDRESS, "main");
        assertThat(answer.preparation()).isEqualTo("one");
        assertThat(answer.address()).isEqualTo(ADDRESS);
        assertThat(answer.branch()).isEqualTo("main");
        assertThat(answer.branchCommit()).isEqualTo(BRANCH_COMMIT);
        assertThat(answer.commit()).isEqualTo(COMMIT);
        assertThat(answer.diff()).isEqualTo(diff);
        assertThat(answer.message()).isEqualTo("Merge task-1");
        assertThat(answer.commits())
                .singleElement()
                .satisfies(
                        commit -> {
                            assertThat(commit.commit()).isEqualTo(COMMIT);
                            assertThat(commit.subject()).isEqualTo("a class");
                        });
        assertThat(answer.files())
                .singleElement()
                .satisfies(
                        file -> {
                            assertThat(file.path()).isEqualTo("project.yml");
                            assertThat(file.rank()).isEqualTo("DANGEROUS");
                            assertThat(file.reason()).isEqualTo("says what a task may do");
                            assertThat(
                                            List.of(
                                                    (long) file.added(),
                                                    (long) file.removed(),
                                                    (long) file.addedIgnoringLineEndings(),
                                                    (long) file.removedIgnoringLineEndings()))
                                    .containsExactly(1L, 2L, 3L, 4L);
                        });
        assertThat(answer.keys())
                .singleElement()
                .satisfies(
                        key -> {
                            assertThat(key.type()).isEqualTo("ssh-ed25519");
                            assertThat(key.fingerprint()).isEqualTo("SHA256:x");
                            assertThat(key.comment()).isEqualTo("work key");
                            assertThat(key.configured()).isTrue();
                        });

        final var merge = methods.make(make());

        assertThat(made).containsExactly("one", COMMIT, BRANCH_COMMIT, "SHA256:x");
        assertThat(merge.merge()).isEqualTo("c".repeat(40));
        assertThat(merge.branch()).isEqualTo("main");
        assertThat(discarded).isEmpty();
    }

    @Test
    void anAnswerThatDoesNotFitWholeIsRefusedAndCannotBeMade() {
        // Within the limit as text and beyond it as JSON, where each of these takes six bytes.
        diff = "\u0001".repeat(1000);
        final SignedMergeMethods methods = methods(4000);

        assertThatThrownBy(() -> methods.prepare(request("")))
                .isInstanceOfSatisfying(
                        MergeTooLarge.class,
                        ex -> {
                            assertThat(ex.limit()).isEqualTo(4000);
                            assertThat(ex.bytes()).isGreaterThan(6000);
                        });
        assertThat(discarded).containsExactly("one");
    }

    @Test
    void aBundleThatIsNoBase64IsRefusedByNameBeforeAnythingIsAsked() {
        assertThatThrownBy(() -> methods(AnswerSize.MOST).prepare(request("no base64!")))
                .isInstanceOfSatisfying(
                        InvalidParameter.class,
                        ex -> assertThat(ex.parameter()).isEqualTo("bundle"));
        assertThat(asked).isEmpty();
    }

    @Test
    void eachRefusalIsAnsweredByItsOwnNameWithWhatThePersonNeedsNext() {
        final Map<MergeRefused, Map.Entry<String, Map<String, Object>>> all =
                Map.ofEntries(
                        said(
                                new MergeRefused.NotTaken("branch", "w"),
                                "InvalidParameter",
                                Map.of("parameter", "branch")),
                        said(
                                new MergeRefused.Moved("n", "r", "w"),
                                "MovedSinceReview",
                                Map.of("name", "n", "reviewed", "r", "now", "w")),
                        said(
                                new MergeRefused.AlreadyThere("n"),
                                "AlreadyUpstream",
                                Map.of("name", "n")),
                        said(
                                new MergeRefused.Conflict(List.of("a", "b")),
                                "MergeConflict",
                                Map.of("files", List.of("a", "b"))),
                        said(
                                new MergeRefused.TooLarge("n", 5, 4),
                                "MergeTooLarge",
                                Map.of("bytes", 5L, "limit", 4L)),
                        said(
                                new MergeRefused.NotTheProjects("a", "e"),
                                "NotTheProjectsRepository",
                                Map.of("address", "a", "expected", "e")),
                        said(new MergeRefused.NoAuthor(), "NoAuthor", Map.of()),
                        said(
                                new MergeRefused.NoCredential("EXPIRED", "d"),
                                "MergeCredentialMissing",
                                Map.of("outcome", "EXPIRED", "detail", "d")),
                        said(new MergeRefused.NoKey("d"), "NoSigningKey", Map.of("detail", "d")),
                        said(
                                new MergeRefused.Unreadable("NOT_FOUND", "d", "f"),
                                "UpstreamUnreadable",
                                Map.of("cause", "NOT_FOUND", "detail", "d", "fix", "f")),
                        said(
                                new MergeRefused.BranchMoved("b", "w"),
                                "BranchMoved",
                                Map.of("branch", "b", "now", "w")),
                        said(
                                new MergeRefused.NotSigned("d"),
                                "SigningFailed",
                                Map.of("detail", "d")),
                        said(new MergeRefused.Gone(), "PreparationGone", Map.of()),
                        said(
                                new MergeRefused.NotPushed("d"),
                                "MergePushRefused",
                                Map.of("detail", "d")));
        assertThat(all.keySet().stream().map(each -> (Object) each.getClass()))
                .as("every refusal there is")
                .containsExactlyInAnyOrder((Object[]) MergeRefused.class.getPermittedSubclasses());
        final SignedMergeMethods methods = methods(AnswerSize.MOST);
        all.forEach(
                (refusal, expected) -> {
                    refused = refusal;
                    assertThatThrownBy(() -> methods.prepare(request("")))
                            .isInstanceOfSatisfying(
                                    ContractException.class, ex -> answers(ex, expected));
                    assertThatThrownBy(() -> methods.make(make()))
                            .isInstanceOfSatisfying(
                                    ContractException.class, ex -> answers(ex, expected));
                });
    }

    private static void answers(
            final ContractException ex, final Map.Entry<String, Map<String, Object>> expected) {
        assertThat(ex.error()).isEqualTo(expected.getKey());
        assertThat(ex.parameters()).as(ex.error()).isEqualTo(expected.getValue());
    }

    private static Map.Entry<MergeRefused, Map.Entry<String, Map<String, Object>>> said(
            final MergeRefused refusal, final String error, final Map<String, Object> parameters) {
        return Map.entry(refusal, Map.entry(error, parameters));
    }

    @Test
    void theDaemonServesBothToItsOwnerAloneAndNoTaskIsOfferedThem(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                        args -> 0);
        try (ReadingSweep sweep = new ReadingSweep(Duration.ofHours(1));
                TestServer server =
                        TestServer.of(
                                dir.resolve("s"),
                                contracts ->
                                        GateMethods.add(
                                                contracts,
                                                GateParts.merges(
                                                        dir,
                                                        SignedMergeMethods.of(context, sweep))))) {
            Thread.ofVirtual().start(server);
            for (final String call : List.of("SignedMergePrepare", "SignedMergeMake")) {
                assertThat(server.allowedOf(call))
                        .as(call)
                        .contains(org.fuin.porelo.contracts.http.Allowed.OWNER);
            }
            try (DaemonClient client = new DaemonClient(server.socket())) {
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                "SignedMergePrepare",
                                                Map.of(
                                                        "project", "shop",
                                                        "name", "task-1",
                                                        "commit", COMMIT,
                                                        "bundle", "",
                                                        "address", "http://forge.example/shop")))
                        .isInstanceOfSatisfying(
                                ContractException.class,
                                ex -> assertThat(ex.error()).isEqualTo("InvalidParameter"));
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                "SignedMergeMake",
                                                Map.of(
                                                        "preparation",
                                                        "none",
                                                        "commit",
                                                        COMMIT,
                                                        "branchCommit",
                                                        BRANCH_COMMIT,
                                                        "fingerprint",
                                                        "SHA256:x")))
                        .isInstanceOfSatisfying(
                                ContractException.class,
                                ex -> assertThat(ex.error()).isEqualTo("PreparationGone"));
            }
        }
        assertThat(McpMethods.answer().never()).contains("SignedMergePrepare", "SignedMergeMake");
    }
}
