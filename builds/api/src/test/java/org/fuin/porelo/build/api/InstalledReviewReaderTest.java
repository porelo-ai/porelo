package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InstalledReviewReaderTest {

    private static final ForgeAccess ACCESS =
            new ForgeAccess("https://forge.example/", "secret-token");

    private static final String OPEN = "https://forge.example/owner/name/pull/1";

    @TempDir Path directory;

    @Test
    void asksAnAdapterOverItsSocketAndHandsEachPageOnAsTheBytesItSent() throws IOException {
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(FakeReviewReader.class), "fake"),
                        socket(),
                        address -> () -> {})) {

            assertThat(reader.forge()).as("the forge it was asked for").isEqualTo("fake");
            final ConversationPage first = reader.comments(ACCESS, OPEN, null);
            assertThat(first.document())
                    .as("the first page's bytes, neither JSON nor ASCII, unread")
                    .isEqualTo(FakeReviewReader.FIRST_PAGE.getBytes(StandardCharsets.UTF_8));
            assertThat(first.cursor()).as("where the next page starts").isEqualTo("after-first");
            final ConversationPage last = reader.comments(ACCESS, OPEN, first.cursor());
            assertThat(last)
                    .as("the last page, without a cursor")
                    .isEqualTo(ConversationPage.of(FakeReviewReader.LAST_PAGE, null));
        }
    }

    @Test
    void readsAPullRequestsFactsAndTheOpenOneFromABranch() throws IOException {
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(FakeReviewReader.class), "fake"),
                        socket(),
                        address -> () -> {})) {

            assertThat(reader.pullRequest(ACCESS, OPEN))
                    .as("an open pull request, approved at its head")
                    .isEqualTo(
                            new ReviewFacts(
                                    "https://forge.example/owner/name",
                                    "a".repeat(40),
                                    "b".repeat(40),
                                    "c".repeat(40),
                                    ReviewFacts.State.OPEN,
                                    true,
                                    null,
                                    null,
                                    null,
                                    null,
                                    PullRequestOpening.UNKNOWN));
            assertThat(reader.pullRequest(ACCESS, "https://forge.example/owner/name/pull/2"))
                    .as("a merged one names its merge commit and the branch it went onto")
                    .satisfies(
                            facts -> {
                                assertThat(facts.state())
                                        .as("state")
                                        .isEqualTo(ReviewFacts.State.MERGED);
                                assertThat(facts.mergeCommit())
                                        .as("merge commit")
                                        .isEqualTo("d".repeat(40));
                                assertThat(facts.mergedHead()).as("merged head").isEqualTo("main");
                                assertThat(facts.decidedAt())
                                        .as("when the forge merged it")
                                        .isEqualTo(java.time.Instant.parse("2026-11-20T10:15:30Z"));
                            });
            assertThat(
                            reader.pullRequestOf(
                                    ACCESS, "git@forge.example:owner/name.git", "porelo/t", null))
                    .as("the open pull request from the branch")
                    .isEqualTo(OPEN);
            assertThat(
                            reader.pullRequestOf(
                                    ACCESS, "git@forge.example:owner/name.git", "other", null))
                    .as("none open from another branch")
                    .isNull();
            assertThatThrownBy(
                            () ->
                                    reader.pullRequestOf(
                                            ACCESS,
                                            "git@elsewhere.example:owner/name.git",
                                            "porelo/t",
                                            null))
                    .as("an upstream on another host than the instance, before the token goes out")
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageNotContaining(ACCESS.token());
        }
    }

    @Test
    void resolvesAThreadAndHearsAThreadItDoesNotHold() throws IOException {
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(FakeReviewReader.class), "fake"),
                        socket(),
                        address -> () -> {})) {

            assertThatCode(() -> reader.resolve(ACCESS, OPEN, FakeReviewReader.RESOLVABLE))
                    .as("a thread the forge resolves answers nothing")
                    .doesNotThrowAnyException();
            assertThatCode(() -> reader.resolve(ACCESS, OPEN, FakeReviewReader.RESOLVABLE))
                    .as("a second call for the same thread is done too")
                    .doesNotThrowAnyException();
            assertThatThrownBy(() -> reader.resolve(ACCESS, OPEN, "404"))
                    .as("a thread the pull request does not hold")
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .as("reason")
                                            .isEqualTo(ForgeReviewRefused.Reason.NO_SUCH_THREAD));
            assertThatThrownBy(() -> reader.resolve(ACCESS, OPEN, "seven"))
                    .as("a thread id that is no decimal number is not sent")
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void postsASubmissionAsTheBytesItWasGivenAndHearsItsThread() throws IOException {
        final String submission = "{\"kind\": \"submission\", \"text\": \"Grüße\"}";
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(FakeReviewReader.class), "fake"),
                        socket(),
                        address -> () -> {})) {

            assertThat(reader.post(ACCESS, OPEN, submission.getBytes(StandardCharsets.UTF_8), true))
                    .as("the thread the adapter derived from exactly what it received")
                    .isEqualTo(FakeReviewReader.threadOf(submission));
            assertThatThrownBy(() -> reader.post(ACCESS, OPEN, new byte[] {(byte) 0xc3}, true))
                    .as("a submission that is not UTF-8 is not sent")
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void hearsEachRefusalAsTheReasonTheContractNames() throws IOException {
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(FakeReviewReader.class), "fake"),
                        socket(),
                        address -> () -> {})) {

            assertThatThrownBy(() -> reader.post(ACCESS, OPEN, bytes("rate"), true))
                    .as("a rate limit, with when to ask again")
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            refused -> {
                                assertThat(refused.reason())
                                        .as("reason")
                                        .isEqualTo(ForgeReviewRefused.Reason.RATE_LIMITED);
                                assertThat(refused.retryAfterSeconds())
                                        .as("retry after")
                                        .isEqualTo(30);
                            });
            assertThatThrownBy(() -> reader.post(ACCESS, OPEN, bytes("general"), true))
                    .as("what profile 2 cannot carry, naming it")
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            refused -> {
                                assertThat(refused.reason())
                                        .as("reason")
                                        .isEqualTo(ForgeReviewRefused.Reason.NOT_IN_PROFILE);
                                assertThat(refused.field())
                                        .as("field")
                                        .isEqualTo("general comment");
                            });
            assertThatThrownBy(() -> reader.post(ACCESS, OPEN, bytes("orphan"), true))
                    .as("a thread the pull request does not hold")
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .as("reason")
                                            .isEqualTo(ForgeReviewRefused.Reason.NO_SUCH_THREAD));
            assertThatThrownBy(
                            () ->
                                    reader.pullRequest(
                                            ACCESS, "https://forge.example/owner/name/pull/404"))
                    .as("no such pull request")
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .as("reason")
                                            .isEqualTo(
                                                    ForgeReviewRefused.Reason
                                                            .NO_SUCH_PULL_REQUEST));
            assertThatThrownBy(
                            () ->
                                    reader.comments(
                                            new ForgeAccess(ACCESS.api(), "wrong"), OPEN, null))
                    .as("a refused token")
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .as("reason")
                                            .isEqualTo(
                                                    ForgeReviewRefused.Reason.CREDENTIAL_REFUSED));
            assertThatThrownBy(() -> reader.post(ACCESS, OPEN, bytes("broken"), true))
                    .as(
                            "the adapter's own failure is a fault of the installation, without the"
                                    + " token")
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining(ReviewProtocol.INTERFACE + ".Failed")
                    .hasMessageContaining("the adapter broke")
                    .hasMessageNotContaining(ACCESS.token());
        }
    }

    @Test
    void aPostWhoseAdapterEndedBeforeItAnsweredIsAnUnknownOutcomeNeverSentAgain()
            throws IOException {
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(FakeReviewReader.class), "fake"),
                        socket(),
                        address -> () -> {})) {

            assertThatThrownBy(() -> reader.post(ACCESS, OPEN, bytes("halt"), true))
                    .as("sent, and no answer says whether it was written")
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .as("reason")
                                            .isEqualTo(
                                                    ForgeReviewRefused.Reason
                                                            .WRITE_OUTCOME_UNKNOWN));
            assertThat(reader.comments(ACCESS, OPEN, null).cursor())
                    .as("the adapter is started again for the next question")
                    .isEqualTo("after-first");
        }
    }

    @Test
    void refusesAnAdapterThatDescribesAnotherReviewVersionByName() throws IOException {
        final Path executable = java(OtherReviewVersion.class);
        assertThatThrownBy(
                        () ->
                                new InstalledReviewReader(
                                        "fake",
                                        Catalogs.of(executable, "fake"),
                                        socket(),
                                        address -> () -> {}))
                .as("another version is refused before anything is asked")
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("The adapter fake")
                .hasMessageContaining("Review 1.0; this Porelo serves Review 2.0")
                .hasMessageContaining("this Porelo serves");
        assertThat(socket()).as("a refused adapter leaves no socket").doesNotExist();
    }

    @Test
    void refusesAnAdapterThatReadsNoReviewByName() throws IOException {
        final Path executable = java(FakeReader.class);
        assertThatThrownBy(
                        () ->
                                new InstalledReviewReader(
                                        "fake",
                                        Catalogs.of(executable, "fake"),
                                        socket(),
                                        address -> () -> {}))
                .as("a build reader alone serves no review")
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("The adapter fake offers no review service");
    }

    @Test
    void refusesAnAdapterOfAnotherForge() throws IOException {
        assertThatThrownBy(
                        () ->
                                new InstalledReviewReader(
                                        "forge",
                                        Catalogs.of(java(FakeReviewReader.class), "forge"),
                                        socket(),
                                        address -> () -> {}))
                .as("the forge it reads is the one asked for")
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("The adapter forge is refused")
                .hasMessageContaining("is the adapter 'fake'");
    }

    @Test
    void anAccessNeverPrintsItsToken() {
        assertThat(new ForgeAccess("https://forge.example/api", "secret-token").toString())
                .as("an access names its API, never its token")
                .contains("https://forge.example/api")
                .doesNotContain("secret-token");
    }

    /** An adapter that describes the build service and version 1 of the review service. */
    public static final class OtherReviewVersion {

        /**
         * Serves.
         *
         * @param arguments {@code --limits <line> serve <socket>}: the socket comes last.
         */
        public static void main(final String[] arguments) {
            if (arguments[arguments.length - 1].equals("describe")) {
                System.out.println(
                        org.fuin.porelo.wire.Json.write(
                                new AdapterDescription(
                                                "fake",
                                                List.of(
                                                        new AdapterDescription.Service(
                                                                "review",
                                                                "Review",
                                                                1,
                                                                List.of("read"),
                                                                List.of("token")),
                                                        AdapterDescription.Service.of(
                                                                ForgeContracts.BUILD,
                                                                List.of("token"),
                                                                "read-status")),
                                                List.of())
                                        .asMap()));
                return;
            }
            try (VarlinkServer server =
                    new VarlinkServer(
                            Path.of(arguments[arguments.length - 1]), AdapterProtocol.INTERFACE)) {
                server.method(
                        "Describe",
                        Allowed.OWNER,
                        (caller, parameters, replies) ->
                                replies.last(
                                        new AdapterDescription(
                                                        "fake",
                                                        List.of(
                                                                new AdapterDescription.Service(
                                                                        "review",
                                                                        "Review",
                                                                        1,
                                                                        List.of("read"),
                                                                        List.of("token")),
                                                                AdapterDescription.Service.of(
                                                                        ForgeContracts.BUILD,
                                                                        List.of("token"),
                                                                        "read-status")),
                                                        List.of())
                                                .asMap()));
                System.out.println("ready " + arguments[arguments.length - 1]);
                System.out.flush();
                server.run();
            }
        }
    }

    /** An adapter that serves review but leaves out every optional function but comment. */
    public static final class ReadOnlyReview {

        /**
         * Runs it.
         *
         * @param arguments As every adapter takes them.
         */
        public static void main(final String[] arguments) {
            BuildMain.run(
                    new FakeReviewReader(Set.of("open", "thread-resolve", "approve", "merge")),
                    arguments);
        }
    }

    @Test
    void opensAPullRequestOnceAndThenFindsTheOpenOne() throws IOException {
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(FakeReviewReader.class), "fake"),
                        socket(),
                        address -> () -> {})) {

            assertThat(reader.serves("open")).isTrue();
            assertThat(
                            reader.open(
                                    ACCESS,
                                    "git@forge.example:owner/name.git",
                                    "porelo/t",
                                    null,
                                    null,
                                    null))
                    .as("no title given: the adapter takes its own")
                    .isEqualTo(
                            new PullRequest(
                                    "https://forge.example/owner/name/pulls/1#head subject", true));
            assertThat(
                            reader.open(
                                    ACCESS,
                                    "git@forge.example:owner/name.git",
                                    "porelo/t",
                                    "Fix the login",
                                    null,
                                    null))
                    .as("asked again, the open one is answered and nothing is opened")
                    .isEqualTo(
                            new PullRequest(
                                    "https://forge.example/owner/name/pulls/1#Fix the login",
                                    false));
        }
    }

    @Test
    void anAdapterThatLeavesOutAFunctionIsNeverSentAGuessedCallForIt() throws IOException {
        // The raw adapter answers a method it does not expect with a frame that is none: a call
        // sent
        // to it would not come back as the refusal by name.
        try (InstalledReviewReader raw =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(RawReviewAdapter.class), "fake"),
                        socket(),
                        address -> () -> {})) {

            assertThat(raw.serves("open")).isFalse();
            assertThatThrownBy(
                            () ->
                                    raw.open(
                                            ACCESS,
                                            "git@forge.example:owner/name.git",
                                            "b",
                                            null,
                                            null,
                                            null))
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            refused -> {
                                assertThat(refused.function()).isEqualTo("open");
                                assertThat(refused.getMessage()).contains("fake");
                            });
            assertThatThrownBy(() -> raw.approve(ACCESS, OPEN, "a".repeat(40)))
                    .isInstanceOf(FunctionNotSupported.class);
            assertThatThrownBy(() -> raw.merge(ACCESS, OPEN, "a".repeat(40)))
                    .isInstanceOf(FunctionNotSupported.class);
        }
    }

    @Test
    void asksHowTheInstanceGrantsATokenWithoutLendingOneAndHandsOnTheClientItWasGiven()
            throws IOException {
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(FakeReviewReader.class), "fake"),
                        socket(),
                        address -> () -> {})) {

            assertThat(reader.serves("sign-in")).as("described").isTrue();
            assertThat(reader.signIn("https://forge.example/", "registered-client"))
                    .as("a device grant, with the client the person's settings name")
                    .isEqualTo(
                            new SignInGrant(
                                    SignInGrant.Kind.DEVICE,
                                    "https://forge.example/login/device/code",
                                    "https://forge.example/login/token",
                                    "registered-client",
                                    "repo"));
            assertThat(reader.signIn("https://forge.example/browser/", null))
                    .as("a browser grant, and no client id where none was given")
                    .satisfies(
                            grant -> {
                                assertThat(grant.kind()).isEqualTo(SignInGrant.Kind.BROWSER);
                                assertThat(grant.clientId()).isNull();
                            });
        }
    }

    @Test
    void anAdapterThatLeavesSignInOutIsRefusedByNameAndNothingIsSent() throws IOException {
        try (InstalledReviewReader raw =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(RawReviewAdapter.class), "fake"),
                        socket(),
                        address -> () -> {})) {

            assertThat(raw.serves("sign-in")).isFalse();
            assertThatThrownBy(() -> raw.signIn("https://forge.example/", null))
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            refused -> {
                                assertThat(refused.function()).isEqualTo("sign-in");
                                assertThat(refused.getMessage()).contains("fake");
                            });
        }
    }

    @Test
    void approvesAndMergesAtTheHeadAndHearsAMovedHead() throws IOException {
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(FakeReviewReader.class), "fake"),
                        socket(),
                        address -> () -> {})) {

            assertThatCode(() -> reader.approve(ACCESS, OPEN, "a".repeat(40)))
                    .doesNotThrowAnyException();
            assertThat(reader.merge(ACCESS, OPEN, "a".repeat(40))).isEqualTo("d".repeat(40));
            assertThatThrownBy(() -> reader.merge(ACCESS, OPEN, "e".repeat(40)))
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            refused -> {
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.HEAD_MOVED);
                                assertThat(refused.field()).isEqualTo("a".repeat(40));
                            });
        }
    }

    @Test
    void aThreadIsNotResolvedByAnAdapterThatLeavesThatFunctionOut() throws IOException {
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(ReadOnlyReview.class), "fake"),
                        socket(),
                        address -> () -> {})) {

            assertThatThrownBy(() -> reader.resolve(ACCESS, OPEN, FakeReviewReader.RESOLVABLE))
                    .as("said by the adapter's name, where there was a forge refusal before")
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            refused -> {
                                assertThat(refused.function()).isEqualTo("thread-resolve");
                                assertThat(refused.getMessage()).contains("fake");
                            });
            assertThat(reader.post(ACCESS, OPEN, bytes("still"), true))
                    .as("what it serves still answers")
                    .isEqualTo(FakeReviewReader.threadOf("still"));
        }
    }

    @Test
    void aReplyIsNeverSentToAnAdapterThatServesOnlyThreadOpen() throws IOException {
        final Path posts = directory.resolve("posts.txt");
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(
                                recording(posts, "comment,open,thread-resolve,approve,merge"),
                                "fake"),
                        socket(),
                        address -> () -> {})) {

            assertThat(reader.serves("thread-open")).isTrue();
            assertThat(reader.serves("comment")).isFalse();
            assertThatThrownBy(() -> reader.post(ACCESS, OPEN, bytes("a reply"), false))
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            refused -> {
                                assertThat(refused.function()).isEqualTo("comment");
                                assertThat(refused.getMessage()).contains("fake");
                            });
            assertThat(posts).as("nothing reached the adapter").doesNotExist();
            assertThat(reader.post(ACCESS, OPEN, bytes("a new thread"), true))
                    .as("the function it serves answers")
                    .isEqualTo(FakeReviewReader.threadOf("a new thread"));
        }
        assertThat(Files.readAllLines(posts)).containsExactly("a new thread");
    }

    @Test
    void refusesToLendATokenToAnAdapterWhoseReviewServiceTakesNoneBeforeAnythingIsSent()
            throws IOException {
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(ReviewSshKeyOnly.class), "fake"),
                        socket(),
                        address -> () -> {})) {
            assertThatThrownBy(() -> reader.comments(ACCESS, OPEN, null))
                    .isInstanceOfSatisfying(
                            AdapterRefused.class,
                            refused -> {
                                assertThat(refused.reason())
                                        .isEqualTo(AdapterRefused.Reason.CREDENTIAL_KIND_REFUSED);
                                assertThat(refused.getMessage())
                                        .contains("review service of the adapter fake")
                                        .contains("takes no credential of kind token");
                            });
        }
        assertThat(directory.resolve("called")).as("no call was sent").doesNotExist();
    }

    /** An adapter whose review service takes an ssh key alone; any call it gets is recorded. */
    public static final class ReviewSshKeyOnly {

        /**
         * Serves.
         *
         * @param arguments {@code --limits <line> serve <socket>}: the socket comes last.
         */
        public static void main(final String[] arguments) {
            if (arguments[arguments.length - 1].equals("describe")) {
                System.out.println(
                        org.fuin.porelo.wire.Json.write(
                                AdapterDescription.of(
                                                "fake",
                                                List.of(),
                                                AdapterDescription.Service.of(
                                                        ForgeContracts.REVIEW,
                                                        List.of("ssh-key"),
                                                        "read"),
                                                AdapterDescription.Service.of(
                                                        ForgeContracts.BUILD,
                                                        List.of("token"),
                                                        "read-status"))
                                        .asMap()));
                return;
            }
            final Path socket = Path.of(arguments[arguments.length - 1]);
            try (VarlinkServer server = new VarlinkServer(socket, AdapterProtocol.INTERFACE)) {
                server.method(
                        "Describe",
                        Allowed.OWNER,
                        (caller, parameters, replies) ->
                                replies.last(
                                        AdapterDescription.of(
                                                        "fake",
                                                        List.of(),
                                                        AdapterDescription.Service.of(
                                                                ForgeContracts.REVIEW,
                                                                List.of("ssh-key"),
                                                                "read"),
                                                        AdapterDescription.Service.of(
                                                                ForgeContracts.BUILD,
                                                                List.of("token"),
                                                                "read-status"))
                                                .asMap()));
                server.serving(ReviewProtocol.INTERFACE, "interface " + ReviewProtocol.INTERFACE);
                server.method(
                        ReviewProtocol.INTERFACE,
                        "PullRequestOf",
                        Allowed.OWNER,
                        (caller, parameters, replies) -> {
                            record(socket, "PullRequestOf");
                            replies.last(Map.of());
                        });
                System.out.println("ready " + socket);
                System.out.flush();
                server.run();
            }
        }

        private static void record(final Path socket, final String call) {
            try {
                Files.writeString(socket.resolveSibling("called"), call);
            } catch (IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
        }
    }

    @Test
    void aPostPastOneMebibyteIsRefusedBeforeItIsSent() throws IOException {
        final Path posts = directory.resolve("posts.txt");
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(recording(posts), "fake"),
                        socket(),
                        address -> () -> {})) {

            assertThatThrownBy(
                            () ->
                                    reader.post(
                                            ACCESS,
                                            OPEN,
                                            new byte[ReviewProtocol.MOST_PAGE_BYTES + 1],
                                            true))
                    .as("a submission past the bound a document has")
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(posts).as("nothing reached the adapter").doesNotExist();
    }

    @Test
    void aPostThatTimesOutIsAnUnknownOutcomeAndIsNeverSentAgain() throws IOException {
        final Path posts = directory.resolve("posts.txt");
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(recording(posts), "fake"),
                        socket(),
                        org.fuin.porelo.wire.LimitFactors.parse("services=0.1"),
                        address -> () -> {})) {

            assertThatThrownBy(() -> reader.post(ACCESS, OPEN, bytes("slow"), true))
                    .as("sent, and no answer came in time")
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .as("reason")
                                            .isEqualTo(
                                                    ForgeReviewRefused.Reason
                                                            .WRITE_OUTCOME_UNKNOWN));
            assertThat(reader.comments(ACCESS, OPEN, null).cursor())
                    .as("a new adapter answers the next question")
                    .isEqualTo("after-first");
        }
        assertThat(Files.readAllLines(posts))
                .as("the post reached the adapter once")
                .containsExactly("slow");
    }

    @Test
    void anAdaptersOwnUnknownOutcomeAndUnreachableAreHeardAsThemselves() throws IOException {
        try (InstalledReviewReader reader =
                        new InstalledReviewReader(
                                "fake",
                                Catalogs.of(java(FakeReviewReader.class), "fake"),
                                socket(),
                                address -> () -> {});
                InstalledReviewReader raw =
                        new InstalledReviewReader(
                                "fake",
                                Catalogs.of(java(RawReviewAdapter.class), "fake"),
                                directory.resolve("x.sock"),
                                address -> () -> {})) {

            assertThatThrownBy(() -> reader.post(ACCESS, OPEN, bytes("unreachable"), true))
                    .as("the forge did not answer")
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .as("reason")
                                            .isEqualTo(ForgeReviewRefused.Reason.UNREACHABLE));
            assertThatThrownBy(() -> raw.post(ACCESS, OPEN, bytes("outcome-unknown"), true))
                    .as("the adapter says it cannot tell")
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .as("reason")
                                            .isEqualTo(
                                                    ForgeReviewRefused.Reason
                                                            .WRITE_OUTCOME_UNKNOWN));
        }
    }

    @Test
    void aThreadThatIsNoDecimalIdIsTheAdaptersFault() throws IOException {
        try (InstalledReviewReader raw =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(RawReviewAdapter.class), "fake"),
                        socket(),
                        address -> () -> {})) {
            for (final String answer :
                    new String[] {
                        "thread-empty", "thread-letters", "thread-65", "thread-missing"
                    }) {
                assertThatThrownBy(() -> raw.post(ACCESS, OPEN, bytes(answer), true))
                        .as("%s is no thread", answer)
                        .isInstanceOf(BuildReaderException.class);
            }
        }
    }

    @Test
    void aMalformedAnswerIsAnUnknownOutcomeForAPostAndTheAdaptersFaultOtherwise()
            throws IOException {
        try (InstalledReviewReader raw =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(RawReviewAdapter.class), "fake"),
                        socket(),
                        address -> () -> {})) {

            assertThatThrownBy(() -> raw.post(ACCESS, OPEN, bytes("garbage"), true))
                    .as("a post answered with no frame")
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .as("reason")
                                            .isEqualTo(
                                                    ForgeReviewRefused.Reason
                                                            .WRITE_OUTCOME_UNKNOWN));
            assertThatThrownBy(() -> raw.comments(ACCESS, OPEN, "garbage"))
                    .as("a page answered with no frame")
                    .isInstanceOf(BuildReaderException.class);
            assertThatThrownBy(() -> raw.post(ACCESS, OPEN, bytes("thread-letters"), true))
                    .as("a started-again adapter answers the next question")
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining("thread");
        }
    }

    @Test
    void aCallInterruptedOnItsWayLeavesNoBrokenConnectionForTheNextPost() throws Exception {
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(FakeReviewReader.class), "fake"),
                        socket(),
                        address -> () -> {})) {
            final Thread asking =
                    Thread.ofPlatform()
                            .start(
                                    () -> {
                                        try {
                                            reader.comments(ACCESS, OPEN, "slow");
                                        } catch (RuntimeException ex) {
                                            // Interrupted: what it threw is not the point.
                                        }
                                    });
            Thread.sleep(1500);
            asking.interrupt();
            asking.join(30_000);

            assertThat(reader.post(ACCESS, OPEN, bytes("after"), true))
                    .as("the post reaches a live adapter and is answered")
                    .isEqualTo(FakeReviewReader.threadOf("after"));
        }
    }

    @Test
    void aPageCursorOrFieldPastItsBoundIsRefused() throws IOException {
        try (InstalledReviewReader raw =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(RawReviewAdapter.class), "fake"),
                        socket(),
                        address -> () -> {})) {
            for (final String cursor : new String[] {"huge", "long-cursor", "control-cursor"}) {
                assertThatThrownBy(() -> raw.comments(ACCESS, OPEN, cursor))
                        .as("%s is refused", cursor)
                        .isInstanceOf(BuildReaderException.class);
            }
            assertThatThrownBy(() -> raw.post(ACCESS, OPEN, bytes("field-long"), true))
                    .as("a field past 128 characters")
                    .isInstanceOf(BuildReaderException.class);
            assertThatThrownBy(() -> raw.post(ACCESS, OPEN, bytes("field-null"), true))
                    .as("a null field is an absent one, never the word null")
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            refused -> assertThat(refused.field()).as("field").isEmpty());
        }
    }

    @Test
    void aPullRequestsAddressOrFactsOutOfShapeAreRefused() throws IOException {
        try (InstalledReviewReader raw =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(RawReviewAdapter.class), "fake"),
                        socket(),
                        address -> () -> {})) {
            for (final String branch : new String[] {"evil", "file", "blank", "number", "dots"}) {
                assertThatThrownBy(
                                () ->
                                        raw.pullRequestOf(
                                                ACCESS, "git@forge.example:o/n.git", branch, null))
                        .as("the address answered for %s", branch)
                        .isInstanceOf(BuildReaderException.class);
            }
            for (int pull = 1; pull <= 8; pull++) {
                final String url = "https://forge.example/o/n/pull/" + pull;
                assertThatThrownBy(() -> raw.pullRequest(ACCESS, url))
                        .as("the facts answered for %s", url)
                        .isInstanceOf(BuildReaderException.class);
            }
        }
    }

    @Test
    void theLentTokenNeverReachesAMessageAndAnAdaptersTextIsBounded() throws IOException {
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "fake",
                        Catalogs.of(java(FakeReviewReader.class), "fake"),
                        socket(),
                        address -> () -> {})) {

            assertThatThrownBy(() -> reader.post(ACCESS, OPEN, bytes("leak"), true))
                    .as("a failure that names the token")
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining("[token]")
                    .hasMessageNotContaining(ACCESS.token())
                    .satisfies(
                            failed ->
                                    assertThat(failed.getMessage().length())
                                            .as("bounded")
                                            .isLessThan(1024));
            assertThatThrownBy(() -> reader.post(ACCESS, OPEN, bytes("leak-field"), true))
                    .as("a field that names the token")
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            refused -> {
                                assertThat(refused.field())
                                        .as("field")
                                        .doesNotContain(ACCESS.token())
                                        .contains("[token]");
                                assertThat(refused.getMessage())
                                        .as("message")
                                        .doesNotContain(ACCESS.token());
                            });
        }
    }

    private Path recording(final Path posts) throws IOException {
        return recording(posts, "");
    }

    private Path recording(final Path posts, final String leftOut) throws IOException {
        final Path file = directory.resolve("recording-" + System.nanoTime());
        Files.writeString(
                file,
                "#!/bin/sh\n"
                        + FakeReviewReader.LEFT_OUT
                        + "='"
                        + leftOut
                        + "' "
                        + FakeReviewReader.POSTS
                        + "='"
                        + posts
                        + "' exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + FakeReviewReader.class.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }

    private static byte[] bytes(final String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private Path socket() {
        return directory.resolve("r.sock");
    }

    private Path java(final Class<?> main) throws IOException {
        final Path file = directory.resolve("adapter-" + System.nanoTime());
        Files.writeString(
                file,
                "#!/bin/sh\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + main.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }
}
