package org.fuin.porelo.gate.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The records a review at a forge and a held item are made of: what each refuses. */
class ForgeRecordsTest {

    private static final String COMMIT = "a".repeat(40);
    private static final String DIGEST = "b".repeat(64);
    private static final ReviewItem REPLY = new ForgeReply("1001", new Body("Agreed."));

    @Test
    void aForgeAccountWithoutAnIdIsRefusedAndOneWithItIsShownByName() {
        // An account without its id could be any account of that name, renamed or not.
        assertThatThrownBy(() -> new ForgeAccount("forge.example", "", "octocat"))
                .as("an empty account id")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ForgeAccount("forge.example", "583231", "octo\ncat"))
                .as("a name that would break the line it is shown on")
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new ForgeAccount("forge.example", "583231", "octocat").words())
                .as("how it is shown")
                .isEqualTo("forge account octocat");
    }

    @Test
    void aForgeReplyWithoutAThreadIdIsRefused() {
        // A reply that names no thread would land in none, or in whichever a reader guesses.
        assertThatThrownBy(() -> new ForgeReply(" ", new Body("Agreed.")))
                .as("a blank thread id")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ForgeReply("1".repeat(65), new Body("Agreed.")))
                .as("a thread id over profile 2's 64 characters")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aHeldItemWithoutADigestOrAFullPinnedCommitIsRefused() {
        // A decision names the digest it was shown; without one a changed text could be released.
        assertThatThrownBy(() -> held(COMMIT, ""))
                .as("no digest")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> held("abc123", DIGEST))
                .as("a pinned commit not in full")
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(held(COMMIT, DIGEST).state()).as("a whole one").isEqualTo(HeldState.UNDECIDED);
    }

    @Test
    void aPullRequestWhoseAddressIsNotHttpsIsRefused() {
        // Its address is handed to an adapter that reads with a lent token; never over plain http.
        assertThatThrownBy(() -> PullRequestRef.of(URI.create("http://forge.example/o/r/pull/12")))
                .as("http")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () -> PullRequestRef.of(URI.create("https://me@forge.example/o/r/pull/12")))
                .as("a user in the address")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                new PullRequestRef(
                                        "forge-b.example",
                                        URI.create("https://forge.example/o/r/pull/12")))
                .as("a forge other than the address's host")
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(PullRequestRef.of(URI.create("https://forge.example/o/r/pull/12")).forge())
                .as("the forge is the address's host")
                .isEqualTo("forge.example");
    }

    @Test
    void aPullRequestsPathIsItsRepositorysAndItsNumberAndCarriesNothingElse() {
        // A payload could ride in a path segment the filter and the profile otherwise let through.
        for (final String path :
                List.of(
                        "/o/r/pull/%41",
                        "/o/r/pull/12/",
                        "/r/12",
                        "/o/r/pull/x",
                        "/o//r/pull/12",
                        "/o/../r/pull/12",
                        "/o/./pull/12")) {
            assertThatThrownBy(() -> PullRequestRef.of(URI.create("https://forge.example" + path)))
                    .as(path)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(
                        PullRequestRef.of(
                                        URI.create(
                                                "https://forge-b.example/g/s/r/-/merge_requests/42"))
                                .forge())
                .as("a forge with a longer pull request path")
                .isEqualTo("forge-b.example");
    }

    @Test
    void aDecisionFitsOnlyItsDirection() {
        // Releasing an incoming comment would make no sense; passing an outgoing one neither.
        assertThat(Decision.RELEASE.fits(Direction.OUTGOING)).as("release outgoing").isTrue();
        assertThat(Decision.RELEASE.fits(Direction.INCOMING)).as("release incoming").isFalse();
        assertThat(Decision.PASS.fits(Direction.INCOMING)).as("pass incoming").isTrue();
        assertThat(Decision.DISMISS.fits(Direction.OUTGOING)).as("dismiss outgoing").isFalse();
    }

    @Test
    void aForgeReplyIsJudgedAsAReplyIs() {
        // The same text rules for every reply, whichever thread it names.
        assertThat(CommentFields.check(new ForgeReply("1001", new Body(""))))
                .as("an empty forge reply")
                .contains(new ReviewRefusal(ReviewError.TEXT_REFUSED, "empty"));
        assertThat(CommentFields.check(REPLY)).as("a forge reply with words").isEmpty();
    }

    @Test
    void anOutdatedCommentNamesAFullCommitAndCarriesNoSuggestion() {
        final ForgeAccount octocat = new ForgeAccount("forge.example", "583231", "octocat");
        final LineAnchor gone = new LineAnchor("src/Gone.java", Side.NEW, 88, 88);
        final ReviewComment plain = new ReviewComment(gone, new Body("Why?"), null);
        final ReviewComment suggesting =
                new ReviewComment(gone, new Body("Why?"), new Suggestion("x;\n"));
        final String original = "d".repeat(40);
        assertThat(new ForgeComment("1", "1", octocat, plain, null, original).kept())
                .as("an outdated comment as an item of the conversation")
                .extracting(Kept::originalCommit)
                .isEqualTo(original);
        assertThatThrownBy(() -> new ForgeComment("1", "1", octocat, plain, null, "d".repeat(39)))
                .as("a commit not written in full")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ForgeComment("1", "1", octocat, suggesting, null, original))
                .as("a suggestion for lines that are gone")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theGatesProfileOneWriterAndJournalNeverTakeAForgeItem() {
        // Profile 1 and a push's journal are Porelo's threads; a forge's item there would carry
        // a forge's words under no channel Porelo stamps at the gate.
        final Kept forge =
                new Kept(
                        "g1",
                        "1001",
                        Origin.of(new ForgeAccount("forge.example", "583231", "octocat")),
                        REPLY);
        assertThat(forge.thread()).as("a forge reply kept in its own thread").isEqualTo("1001");
        assertThatThrownBy(() -> new Kept("g2", "1002", Origin.of(new OwnerAccount()), REPLY))
                .as("a forge reply kept in another thread than it names")
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static Held held(final String commit, final String digest) {
        return new Held(
                "h1",
                Direction.OUTGOING,
                "review-1",
                1,
                "https://forge.example/o/r/pull/12",
                commit,
                REPLY,
                null,
                digest,
                Instant.parse("2026-11-25T12:00:00Z"),
                HeldState.UNDECIDED,
                null,
                null);
    }

    @Test
    void aForgeAccountNameThatWouldMisleadWhereItIsShownIsRefused() {
        // The name is the forge's text, shown to the owner account deciding what reaches a run.
        for (final String name : List.of("octo\u202Ecat", "octo\u200Bcat", "octo\u2028cat")) {
            assertThatThrownBy(() -> new ForgeAccount("forge.example", "583231", name))
                    .as("a name with U+" + Integer.toHexString(name.codePointAt(4)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> new ForgeAccount("forge.example", "1".repeat(65), "octocat"))
                .as("an id over 64 characters")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anIncomingHeldItemCarriesItsForgeAccountAndAnOutgoingOneNone() {
        // A passed comment is delivered with its producer, so the hold keeps what the place gave.
        final ForgeAccount octocat = new ForgeAccount("forge.example", "583231", "octocat");
        final Kept received = new Kept("c-7", "1001", Origin.of(octocat), REPLY, null);
        final Held incoming =
                new Held(
                        "h2",
                        Direction.INCOMING,
                        "review-1",
                        1,
                        "https://forge.example/o/r/pull/12",
                        COMMIT,
                        REPLY,
                        received,
                        DIGEST,
                        Instant.parse("2026-11-25T12:00:00Z"),
                        HeldState.UNDECIDED,
                        "unknown-author",
                        null);
        assertThat(incoming.from()).as("the account's name alone").isEqualTo("octocat");
        assertThat(held(COMMIT, DIGEST).from()).as("an outgoing item's writer").isNull();
        assertThatThrownBy(() -> held(COMMIT, DIGEST).in(HeldState.RETRY, null, null))
                .as("a retry without its time")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aHeldItemsStateFitsItsDirection() {
        // A write's states belong to an outgoing item, a run's to an incoming one.
        final Kept received =
                new Kept(
                        "c-7",
                        "1001",
                        Origin.of(new ForgeAccount("forge.example", "583231", "octocat")),
                        REPLY,
                        null);
        final Held incoming = incoming(received, "unknown-author");
        final Held outgoing = held(COMMIT, DIGEST);
        for (final HeldState state :
                List.of(
                        HeldState.RELEASED,
                        HeldState.REFUSED,
                        HeldState.SENDING,
                        HeldState.DELIVERED,
                        HeldState.OUTCOME_UNKNOWN)) {
            assertThatThrownBy(() -> incoming.in(state, "unknown-author", null))
                    .as("an incoming item %s", state)
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(outgoing.in(state, null, null).state())
                    .as("an outgoing item %s", state)
                    .isEqualTo(state);
        }
        assertThatThrownBy(() -> incoming.in(HeldState.NOT_DELIVERED, "unknown-author", null))
                .as("an incoming item not delivered")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> incoming.in(HeldState.RETRY, "unknown-author", Instant.EPOCH))
                .as("an incoming item retried")
                .isInstanceOf(IllegalArgumentException.class);
        for (final HeldState state : List.of(HeldState.PASSED, HeldState.DISMISSED)) {
            assertThatThrownBy(() -> outgoing.in(state, null, null))
                    .as("an outgoing item %s", state)
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(incoming.in(state, "unknown-author", null).state())
                    .as("an incoming item %s", state)
                    .isEqualTo(state);
        }
        for (final HeldState state : List.of(HeldState.UNDECIDED, HeldState.LAPSED)) {
            assertThat(outgoing.in(state, null, null).state())
                    .as("an outgoing item %s", state)
                    .isEqualTo(state);
            assertThat(incoming.in(state, "unknown-author", null).state())
                    .as("an incoming item %s", state)
                    .isEqualTo(state);
        }
    }

    @Test
    void aHeldItemCarriesAReasonExactlyWhereOneBelongs() {
        // An incoming item's reason is the rule it was withheld by; an outgoing one's is only the
        // place's refusal of its write.
        final Kept received =
                new Kept(
                        "c-7",
                        "1001",
                        Origin.of(new ForgeAccount("forge.example", "583231", "octocat")),
                        REPLY,
                        null);
        for (final String rule : java.util.Arrays.asList(null, "", " ")) {
            assertThatThrownBy(() -> incoming(received, rule))
                    .as("an incoming item with the rule [%s]", rule)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(incoming(received, "unknown-author").reason())
                .as("an incoming item's rule")
                .isEqualTo("unknown-author");
        assertThatThrownBy(() -> held(COMMIT, DIGEST).in(HeldState.UNDECIDED, "why", null))
                .as("an undecided outgoing item with a reason")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> held(COMMIT, DIGEST).in(HeldState.NOT_DELIVERED, null, null))
                .as("an outgoing item not delivered without the place's reason")
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(held(COMMIT, DIGEST).in(HeldState.NOT_DELIVERED, "too long", null).reason())
                .as("the place's reason for an item not delivered")
                .isEqualTo("too long");
    }

    private static Held incoming(final Kept received, final @Nullable String rule) {
        return new Held(
                "h3",
                Direction.INCOMING,
                "review-1",
                1,
                "https://forge.example/o/r/pull/12",
                COMMIT,
                REPLY,
                received,
                DIGEST,
                Instant.parse("2026-11-25T12:00:00Z"),
                HeldState.UNDECIDED,
                rule,
                null);
    }

    @Test
    void thePushJournalRefusesAForgeReplyAndAForgeAccountAndKeepsNothing(@TempDir final Path dir)
            throws Exception {
        // A push's threads are Porelo's; a forge's item kept there would speak under no channel.
        final ReviewComments journal =
                new ReviewComments(
                        dir.resolve("review"),
                        Clock.fixed(Instant.parse("2026-11-25T12:00:00Z"), ZoneOffset.UTC));
        final Push push = new Push("shop", "shop", "shop-2", COMMIT, null, "c".repeat(12));
        final Kept opened =
                journal.keep(
                        push,
                        new ReviewComment(
                                new LineAnchor("a.txt", Side.NEW, 1, 1), new Body("Why?"), null),
                        Origin.of(new OwnerAccount()),
                        null);
        assertThatThrownBy(
                        () ->
                                journal.keep(
                                        push,
                                        new ForgeReply(opened.thread(), new Body("Agreed.")),
                                        Origin.of(new OwnerAccount()),
                                        null))
                .as("a forge reply")
                .isInstanceOf(ReviewRefused.class);
        assertThatThrownBy(
                        () ->
                                journal.keep(
                                        push,
                                        new ReviewReply(opened.thread(), new Body("Agreed.")),
                                        Origin.of(
                                                new ForgeAccount(
                                                        "forge.example", "583231", "octocat")),
                                        null))
                .as("a forge account's reply")
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(journal.threads(push))
                .singleElement()
                .satisfies(
                        thread ->
                                assertThat(thread.items())
                                        .as("only the owner account's comment")
                                        .containsExactly(opened));
    }

    @Test
    void theProfileOneWriterRefusesAForgeAccountsItem() {
        // Profile 1 writes a push's threads; a forge account is no producer there.
        final ReviewComment root =
                new ReviewComment(new LineAnchor("a.txt", Side.NEW, 1, 1), new Body("Why?"), null);
        final ReviewThread thread =
                new ReviewThread(
                        "t1",
                        ThreadState.OPEN,
                        List.of(
                                new Kept(
                                        "g1",
                                        "t1",
                                        Origin.of(
                                                new ForgeAccount(
                                                        "forge.example", "583231", "octocat")),
                                        root,
                                        null)));
        final Push push = new Push("shop", "shop", "shop-2", COMMIT, null, "c".repeat(12));
        assertThatThrownBy(() -> new ReviewSarif().page(push, List.of(thread), null))
                .as("a forge account in profile 1")
                .isInstanceOf(IllegalArgumentException.class);
    }
}
