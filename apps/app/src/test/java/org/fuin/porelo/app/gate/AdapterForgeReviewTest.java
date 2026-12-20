package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.api.ConversationPage;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.gate.review.ForgeAccount;
import org.fuin.porelo.gate.review.ForgeCredential;
import org.fuin.porelo.gate.review.ForgePages;
import org.fuin.porelo.gate.review.ForgeReview;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.PullRequestFacts;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.fuin.porelo.gate.review.PullRequestState;
import org.fuin.porelo.gate.review.WriteOutcome;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A forge's review calls through its adapter, started for each call, the adapter a stand-in. */
class AdapterForgeReviewTest {

    private static final String TOKEN = "tok-very-secret";

    private static final ForgeCredential LENT =
            new ForgeCredential("git.token.forge.example", TOKEN);

    private static final PullRequestRef REF =
            PullRequestRef.of(URI.create("https://forge.example/uc/shop/pull/7"));

    private static final ReviewFacts FACTS =
            new ReviewFacts(
                    "https://forge.example/uc/shop",
                    "a".repeat(40),
                    "b".repeat(40),
                    "c".repeat(40),
                    ReviewFacts.State.OPEN,
                    false,
                    null,
                    null,
                    null,
                    new ReviewFacts.Account("583231", "octocat"),
                    org.fuin.porelo.build.api.PullRequestOpening.UNKNOWN);

    /** Answers what it is told and records each call; counts what was opened and closed. */
    private static final class Adapter implements AdapterForgeReview.Session {
        final List<String> calls = new ArrayList<>();
        final List<ForgeAccess> accesses = new ArrayList<>();
        final List<Object> answers = new ArrayList<>();
        int opened;
        int closed;

        private Object next() {
            final Object answer = answers.removeFirst();
            if (answer instanceof RuntimeException thrown) {
                throw thrown;
            }
            return answer;
        }

        @Override
        public ReviewFacts pullRequest(final ForgeAccess access, final String url) {
            calls.add("facts " + url);
            accesses.add(access);
            return (ReviewFacts) next();
        }

        @Override
        public ConversationPage comments(
                final ForgeAccess access, final String url, final @Nullable String cursor) {
            calls.add("comments " + cursor);
            accesses.add(access);
            return (ConversationPage) next();
        }

        @Override
        public String post(
                final ForgeAccess access,
                final String url,
                final byte[] document,
                final boolean opens) {
            calls.add(
                    "post "
                            + (opens ? "opens " : "answers ")
                            + new String(document, StandardCharsets.UTF_8));
            accesses.add(access);
            return (String) next();
        }

        @Override
        public void resolve(final ForgeAccess access, final String url, final String thread) {
            calls.add("resolve " + thread);
            accesses.add(access);
            next();
        }

        @Override
        public void close() {
            closed++;
        }
    }

    private final Adapter adapter = new Adapter();

    private final AdapterForgeReview review =
            new AdapterForgeReview(
                    () -> {
                        adapter.opened++;
                        return adapter;
                    });

    @Test
    void factsAreTheAdaptersAnswerForThePullRequestWithTheLentToken() throws Exception {
        adapter.answers.add(FACTS);

        final PullRequestFacts facts = review.facts(REF, LENT);

        assertThat(facts.ref()).as("the pull request").isEqualTo(REF);
        assertThat(facts.head()).as("its head").isEqualTo("a".repeat(40));
        assertThat(facts.mergeBase()).as("its merge base").isEqualTo("c".repeat(40));
        assertThat(facts.state()).as("its state").isEqualTo(PullRequestState.OPEN);
        assertThat(adapter.accesses)
                .as("the token lent, with its instance's own address as the API")
                .containsExactly(new ForgeAccess("https://forge.example/", TOKEN));
        assertThat(adapter.closed).as("the adapter stopped after the call").isEqualTo(1);
    }

    @Test
    void aSelfHostedInstancesTokenReachesTheAdapterWithThatInstancesAddressAsItsApi()
            throws Exception {
        adapter.answers.add(FACTS);
        final PullRequestRef selfHosted =
                PullRequestRef.of(URI.create("https://forge.self.example:8443/uc/shop/pull/7"));

        review.facts(selfHosted, LENT);

        assertThat(adapter.accesses)
                .as("never the empty API, which is the forge's public one")
                .containsExactly(new ForgeAccess("https://forge.self.example:8443/", TOKEN));
    }

    @Test
    void theAccountTheTokenStandsForIsTheViewerAtThePullRequestsForge() throws Exception {
        adapter.answers.add(FACTS);

        assertThat(review.facts(REF, LENT).viewer())
                .as("the adapter's account, at the forge the pull request is on")
                .isEqualTo(new ForgeAccount("forge.example", "583231", "octocat"));
    }

    @Test
    void aForgeThatDoesNotSayWhichAccountLeavesNoViewer() throws Exception {
        adapter.answers.add(
                new ReviewFacts(
                        FACTS.repository(),
                        FACTS.head(),
                        FACTS.base(),
                        FACTS.mergeBase(),
                        FACTS.state(),
                        false,
                        null,
                        null,
                        null,
                        null,
                        org.fuin.porelo.build.api.PullRequestOpening.UNKNOWN));

        assertThat(review.facts(REF, LENT).viewer()).as("no account is guessed").isNull();
    }

    @Test
    void aPullRequestTheForgeDoesNotKnowIsNoSuchPullRequest() {
        adapter.answers.add(new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST));

        assertThatThrownBy(() -> review.facts(REF, LENT))
                .as("an unknown pull request")
                .isInstanceOfSatisfying(
                        PlaceUnreadable.class,
                        ex ->
                                assertThat(ex.reason())
                                        .as("its reason")
                                        .isEqualTo(PlaceUnreadable.Reason.NO_SUCH_PULL_REQUEST));
        assertThat(adapter.closed).as("stopped all the same").isEqualTo(1);
    }

    @Test
    void anAdapterThatFailsIsUnreachableAndItsWordsAreNotRepeated() {
        adapter.answers.add(new IllegalStateException("bad answer holding " + TOKEN));

        assertThatThrownBy(() -> review.facts(REF, LENT))
                .as("a failing adapter")
                .isInstanceOfSatisfying(
                        PlaceUnreadable.class,
                        ex -> {
                            assertThat(ex.reason())
                                    .as("its reason")
                                    .isEqualTo(PlaceUnreadable.Reason.UNREACHABLE);
                            assertThat(ex.getMessage()).as("no token").doesNotContain(TOKEN);
                            assertThat(ex.getCause()).as("nothing chained").isNull();
                        });
    }

    @Test
    void theConversationIsEveryPageTheCursorsLeadTo() throws Exception {
        adapter.answers.add(ConversationPage.of("{\"p\":1}", "1"));
        adapter.answers.add(ConversationPage.of("{\"p\":2}", null));

        final ForgePages pages = review.conversation(REF, LENT);

        assertThat(pages.pages())
                .as("both pages, unread")
                .extracting(page -> new String(page, StandardCharsets.UTF_8))
                .containsExactly("{\"p\":1}", "{\"p\":2}");
        assertThat(pages.reason()).as("all of it").isNull();
        assertThat(adapter.calls)
                .as("asked in order")
                .containsExactly("comments null", "comments 1");
        assertThat(adapter.opened).as("one adapter for the whole read").isEqualTo(1);
    }

    @Test
    void aRateLimitAfterTheFirstPageHandsOnWhatWasReadAsRateLimited() throws Exception {
        adapter.answers.add(ConversationPage.of("{\"p\":1}", "1"));
        adapter.answers.add(ForgeReviewRefused.rateLimited(30));

        final ForgePages pages = review.conversation(REF, LENT);

        assertThat(pages.pages()).as("the page read").hasSize(1);
        assertThat(pages.reason()).as("why not all").isEqualTo(ConversationRead.RATE_LIMITED);
    }

    @Test
    void noPageAtAllIsAnUnreadablePlace() {
        adapter.answers.add(new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE));

        assertThatThrownBy(() -> review.conversation(REF, LENT))
                .as("nothing read")
                .isInstanceOf(PlaceUnreadable.class);
    }

    @Test
    void aPostTheForgeTookIsDeliveredInTheThreadItNames() {
        adapter.answers.add("9000000001");

        final WriteOutcome outcome =
                review.post(REF, "{\"s\":1}".getBytes(StandardCharsets.UTF_8), true, LENT);

        assertThat(outcome).as("written").isEqualTo(new WriteOutcome.Delivered("9000000001"));
        assertThat(adapter.calls).as("posted once").containsExactly("post opens {\"s\":1}");
    }

    @Test
    void aPostsRefusalsAreTheContractsAnswers() {
        adapter.answers.add(new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_SUCH_THREAD));
        adapter.answers.add(ForgeReviewRefused.rateLimited(12));
        adapter.answers.add(
                new ForgeReviewRefused(ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN));
        adapter.answers.add(new IllegalStateException("broke after sending"));
        final byte[] document = "{}".getBytes(StandardCharsets.UTF_8);

        assertThat(review.post(REF, document, true, LENT))
                .as("a thread the forge does not know")
                .isEqualTo(new WriteOutcome.Refused("NoSuchThread"));
        assertThat(review.post(REF, document, true, LENT))
                .as("a rate limit")
                .isEqualTo(new WriteOutcome.RateLimited(Duration.ofSeconds(12)));
        assertThat(review.post(REF, document, true, LENT))
                .as("sent without an answer")
                .isEqualTo(new WriteOutcome.OutcomeUnknown());
        assertThat(review.post(REF, document, true, LENT))
                .as("a failure that may have gone out")
                .isEqualTo(new WriteOutcome.OutcomeUnknown());
    }

    @Test
    void aResolveIsTheContractsAnswerWithTheLentTokenAndAForgeThatCannotKeepsItsThreadOpen() {
        adapter.answers.add("done");
        adapter.answers.add(new FunctionNotSupported("thread-resolve"));
        adapter.answers.add(new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_SUCH_THREAD));
        adapter.answers.add(
                new ForgeReviewRefused(ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN));
        adapter.answers.add(new IllegalArgumentException("no thread id"));

        assertThat(review.resolve(REF, "1834527690", LENT))
                .as("resolved")
                .isEqualTo(new WriteOutcome.Delivered("1834527690"));
        assertThat(review.resolve(REF, "1834527690", LENT))
                .as("a forge that cannot resolve a thread")
                .isEqualTo(new WriteOutcome.Refused("ResolveUnsupported"));
        assertThat(review.resolve(REF, "1834527690", LENT))
                .as("a thread the forge does not know")
                .isEqualTo(new WriteOutcome.Refused("NoSuchThread"));
        assertThat(review.resolve(REF, "1834527690", LENT))
                .as("sent without an answer")
                .isEqualTo(new WriteOutcome.OutcomeUnknown());
        assertThat(review.resolve(REF, "x", LENT))
                .as("refused before it was sent")
                .isEqualTo(new WriteOutcome.Refused("NoSuchThread"));
        assertThat(adapter.accesses)
                .as("the token lent for each call")
                .containsOnly(new ForgeAccess("https://forge.example/", TOKEN));
    }

    @Test
    void aResolveOnAnAdapterThatDoesNotServeThreadResolveIsRefusedAndKeepsTheThreadOpen() {
        adapter.answers.add(new FunctionNotSupported("fake", "review", "thread-resolve"));

        assertThat(review.resolve(REF, "1834527690", LENT))
                .as("said as the contract's word, never an unknown outcome that is asked again")
                .isEqualTo(new WriteOutcome.Refused(ForgeReview.RESOLVE_UNSUPPORTED))
                .isEqualTo(new WriteOutcome.Refused("ResolveUnsupported"));
        assertThat(adapter.closed).as("the adapter stopped").isEqualTo(1);
    }

    @Test
    void aPostTheAdapterRefusesAsAFunctionItDoesNotServeIsNotInProfileNeverAnUnknownOutcome() {
        adapter.answers.add(new FunctionNotSupported("comment"));

        assertThat(review.post(REF, "{}".getBytes(StandardCharsets.UTF_8), true, LENT))
                .as("nothing was sent, so it is refused and not sent again as unknown")
                .isEqualTo(new WriteOutcome.Refused("NotInProfile"));
    }

    @Test
    void anAdapterThatDoesNotStartPostsNothingAndSaysSo() {
        final AdapterForgeReview none =
                new AdapterForgeReview(
                        () -> {
                            throw new IllegalStateException("not installed");
                        });

        assertThat(none.post(REF, "{}".getBytes(StandardCharsets.UTF_8), true, LENT))
                .as("never sent")
                .isEqualTo(new WriteOutcome.Refused("Unreachable"));
    }

    @Test
    void overPlainHttpATokenIsLentOnlyToTheHostsForgeAtThePortItsFileNames(@TempDir final Path host)
            throws Exception {
        final Path forgeConf = Files.writeString(host.resolve("forge.conf"), "git_port=3000\n");
        final AdapterForgeReview lent =
                new AdapterForgeReview(
                        () -> {
                            adapter.opened++;
                            return adapter;
                        },
                        AdapterForgeReview.lendingAt(
                                forgeConf, FeatureLocks.at(host.resolve("features"))));
        final PullRequestRef onTheForge =
                PullRequestRef.of(URI.create("http://127.0.0.1:3000/uc/shop/pulls/7"));
        adapter.answers.add(
                new ReviewFacts(
                        "http://127.0.0.1:3000/uc/shop",
                        "a".repeat(40),
                        "b".repeat(40),
                        "c".repeat(40),
                        ReviewFacts.State.OPEN,
                        false,
                        null,
                        null,
                        null,
                        null,
                        org.fuin.porelo.build.api.PullRequestOpening.UNKNOWN));

        assertThat(lent.facts(onTheForge, LENT).repository())
                .as("the host's forge, at the port its file names")
                .isEqualTo("http://127.0.0.1:3000/uc/shop");
        assertThat(adapter.accesses)
                .as("lent with the forge's own origin as the API")
                .containsExactly(new ForgeAccess("http://127.0.0.1:3000/", TOKEN));

        final String elsewhere = "http://127.0.0.1:3001/uc/shop/pulls/7";
        final PullRequestRef another = PullRequestRef.of(URI.create(elsewhere));
        assertThatThrownBy(() -> lent.facts(another, LENT))
                .as("another loopback port, which anybody on the machine may listen on")
                .isInstanceOf(PlaceUnreadable.class)
                .hasMessageContaining(elsewhere)
                .hasMessageNotContaining(TOKEN);
        assertThatThrownBy(() -> lent.conversation(another, LENT))
                .as("its conversation")
                .isInstanceOf(PlaceUnreadable.class)
                .hasMessageContaining(elsewhere);
        assertThat(lent.post(another, "{}".getBytes(StandardCharsets.UTF_8), true, LENT))
                .as("a post to it, refused naming the address")
                .isInstanceOfSatisfying(
                        WriteOutcome.Refused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .startsWith("Unreachable")
                                        .contains(elsewhere));
        assertThat(lent.resolve(another, "1834527690", LENT))
                .as("a resolve at it, refused naming the address")
                .isInstanceOfSatisfying(
                        WriteOutcome.Refused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .startsWith("Unreachable")
                                        .contains(elsewhere));
        assertThat(adapter.opened).as("no adapter started for the other port").isEqualTo(1);
        assertThat(adapter.accesses).as("the token lent once, to the forge").hasSize(1);
    }

    @Test
    void withoutAForgeFileNoTokenIsLentOverPlainHttp() {
        final PullRequestRef loopback =
                PullRequestRef.of(URI.create("http://127.0.0.1:3000/uc/shop/pulls/7"));

        assertThatThrownBy(() -> review.facts(loopback, LENT))
                .as("a host that names no forge")
                .isInstanceOf(PlaceUnreadable.class);
        assertThat(adapter.opened).as("no adapter started").isZero();
    }

    @Test
    void whileTheForgeIsBeingTakenOutNoTokenIsLentAndNoAdapterAsked(@TempDir final Path host)
            throws Exception {
        final Path forgeConf = Files.writeString(host.resolve("forge.conf"), "git_port=3000\n");
        final Path features = Files.createDirectories(host.resolve("features"));
        Files.createFile(features.resolve("forge.lock"));
        Files.createDirectory(features.resolve("forge.d"));
        final FeatureLocks locks = FeatureLocks.at(features);
        final AdapterForgeReview lent =
                new AdapterForgeReview(
                        () -> {
                            adapter.opened++;
                            return adapter;
                        },
                        AdapterForgeReview.lendingAt(forgeConf, locks));
        final PullRequestRef onTheForge =
                PullRequestRef.of(URI.create("http://127.0.0.1:3000/uc/shop/pulls/7"));

        final var removal = (FeatureLocks.Taken) locks.take("forge");
        try (AutoCloseable taken = removal.lock()) {
            assertThatThrownBy(() -> lent.facts(onTheForge, LENT))
                    .as("facts while the forge is being taken out")
                    .isInstanceOf(PlaceUnreadable.class)
                    .hasMessageContaining("being taken out");
            assertThat(lent.post(onTheForge, "{}".getBytes(StandardCharsets.UTF_8), true, LENT))
                    .as("a post then")
                    .isInstanceOf(WriteOutcome.Refused.class);
            assertThat(lent.resolve(onTheForge, "1834527690", LENT))
                    .as("a resolve then")
                    .isInstanceOf(WriteOutcome.Refused.class);
        }
        assertThat(adapter.opened).as("no adapter started").isZero();
        assertThat(adapter.accesses).as("no token lent").isEmpty();
    }

    @Test
    void theForgeIsHeldWhileTheAdapterHasTheTokenAndLetGoAfterwards(@TempDir final Path host)
            throws Exception {
        final Path forgeConf = Files.writeString(host.resolve("forge.conf"), "git_port=3000\n");
        final Path features = Files.createDirectories(host.resolve("features"));
        Files.createFile(features.resolve("forge.lock"));
        Files.createDirectory(features.resolve("forge.d"));
        final FeatureLocks locks = FeatureLocks.at(features);
        final List<Object> duringTheCall = new ArrayList<>();
        final AdapterForgeReview lent =
                new AdapterForgeReview(
                        () ->
                                new AdapterForgeReview.Session() {
                                    @Override
                                    public ReviewFacts pullRequest(
                                            final ForgeAccess access, final String url) {
                                        final FeatureLocks.TakeOutcome outcome =
                                                locks.take("forge");
                                        duringTheCall.add(outcome);
                                        if (outcome instanceof FeatureLocks.Taken taken) {
                                            try {
                                                taken.lock().close();
                                            } catch (final Exception ex) {
                                                throw new IllegalStateException(ex);
                                            }
                                        }
                                        return new ReviewFacts(
                                                "http://127.0.0.1:3000/uc/shop",
                                                "a".repeat(40),
                                                "b".repeat(40),
                                                "c".repeat(40),
                                                ReviewFacts.State.OPEN,
                                                false,
                                                null,
                                                null,
                                                null,
                                                null,
                                                org.fuin.porelo.build.api.PullRequestOpening
                                                        .UNKNOWN);
                                    }

                                    @Override
                                    public ConversationPage comments(
                                            final ForgeAccess access,
                                            final String url,
                                            final @Nullable String cursor) {
                                        throw new UnsupportedOperationException();
                                    }

                                    @Override
                                    public String post(
                                            final ForgeAccess access,
                                            final String url,
                                            final byte[] document,
                                            final boolean opens) {
                                        throw new UnsupportedOperationException();
                                    }

                                    @Override
                                    public void resolve(
                                            final ForgeAccess access,
                                            final String url,
                                            final String thread) {
                                        throw new UnsupportedOperationException();
                                    }

                                    @Override
                                    public void close() {}
                                },
                        AdapterForgeReview.lendingAt(forgeConf, locks));

        lent.facts(PullRequestRef.of(URI.create("http://127.0.0.1:3000/uc/shop/pulls/7")), LENT);

        assertThat(duringTheCall)
                .as("a removal is refused while the adapter has the token")
                .singleElement()
                .isInstanceOf(FeatureLocks.HeldBy.class);
        final var after = locks.take("forge");
        assertThat(after)
                .as("the forge let go after the call")
                .isInstanceOf(FeatureLocks.Taken.class);
        ((FeatureLocks.Taken) after).lock().close();
    }

    @Test
    void theBranchAndItsOwnerAreHandedOnAsTheForgeSaidThem() throws Exception {
        adapter.answers.add(
                new ReviewFacts(
                        FACTS.repository(),
                        FACTS.head(),
                        FACTS.base(),
                        FACTS.mergeBase(),
                        FACTS.state(),
                        false,
                        null,
                        null,
                        null,
                        null,
                        new org.fuin.porelo.build.api.PullRequestOpening(
                                null, null, "porelo/old", "uc", "main", null)));
        adapter.answers.add(FACTS);

        final AdapterForgeReview.Sourced said = review.sourced(REF, LENT);
        assertThat(said.branch()).isEqualTo("porelo/old");
        assertThat(said.sourceOwner()).isEqualTo("uc");
        assertThat(said.facts().head()).isEqualTo(FACTS.head());

        final AdapterForgeReview.Sourced unsaid = review.sourced(REF, LENT);
        assertThat(unsaid.branch()).as("what the forge does not say").isNull();
        assertThat(unsaid.sourceOwner()).isNull();
    }
}
