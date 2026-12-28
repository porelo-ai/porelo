package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.fuin.porelo.app.gate.ReleasedSender;
import org.fuin.porelo.app.gate.RunIntake;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.gate.review.Body;
import org.fuin.porelo.gate.review.CommentReading;
import org.fuin.porelo.gate.review.Conversation;
import org.fuin.porelo.gate.review.Decision;
import org.fuin.porelo.gate.review.Direction;
import org.fuin.porelo.gate.review.ForgeCredential;
import org.fuin.porelo.gate.review.Held;
import org.fuin.porelo.gate.review.HeldState;
import org.fuin.porelo.gate.review.HoldJournal;
import org.fuin.porelo.gate.review.Kept;
import org.fuin.porelo.gate.review.Pinned;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.Producer;
import org.fuin.porelo.gate.review.Push;
import org.fuin.porelo.gate.review.ReviewHolds;
import org.fuin.porelo.gate.review.ReviewItem;
import org.fuin.porelo.gate.review.ReviewPlace;
import org.fuin.porelo.gate.review.ReviewPlaces;
import org.fuin.porelo.gate.review.ReviewReply;
import org.fuin.porelo.gate.review.Run;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.gate.review.TaskRights;
import org.fuin.porelo.gate.review.WriteOutcome;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Guards the pass that hands released items to their places: each is written once and its answer
 * marked, a rate limit is waited out from its answer, an unknown outcome is never sent again, a
 * missing place is marked with its reason, a credential that cannot be lent keeps the item due, and
 * one item's failure never keeps the others back.
 */
class ReleasedSenderTest {

    private static final String TASK = "shop-2";

    private static final String PLACE = "https://forge.example/shop/app/pull/7";

    private static final String OTHER_PLACE = "https://forge.example/shop/app/pull/8";

    private static final String EMPTY_PLACE = "https://forge.example/shop/app/pull/10";

    /** What the stand-in lends for a comment at the instance the vault holds no secret for. */
    private static final String EMPTY_ENTRY =
            ReviewStandIns.id("comment", "https://empty.example/");

    private static final String GONE_PLACE = "https://forge.example/shop/app/pull/9";

    private static final String COMMIT = "1".repeat(40);

    /** What the stand-in lends for a comment at the instance of the places. */
    private static final String ENTRY = ReviewStandIns.id("comment", "https://review.example/");

    /** The project the holding rule judged. */
    private static final String PROJECT = "shop";

    private static final Instant START = Instant.parse("2026-11-25T12:00:00Z");

    @Test
    void eachReleasedWriteStatesItsOwnFunction() {
        final Fixture fixture = new Fixture();
        fixture.holds.add(held("reply", PLACE, HeldState.RELEASED, null, null));
        fixture.holds.add(
                held(
                        "resolve",
                        PLACE,
                        HeldState.RELEASED,
                        new org.fuin.porelo.gate.review.ThreadResolve("thread")));
        fixture.holds.add(
                held(
                        "open",
                        PLACE,
                        HeldState.RELEASED,
                        new org.fuin.porelo.gate.review.ReviewComment(
                                new org.fuin.porelo.gate.review.LineAnchor(
                                        "src/Cart.java",
                                        org.fuin.porelo.gate.review.Side.NEW,
                                        3,
                                        3),
                                new Body("said"),
                                null)));
        assertThat(fixture.sender().send())
                .as("all allowed writes are handed to the place")
                .isEqualTo(3);
        assertThat(fixture.needs)
                .extracting(need -> need.need().account())
                .as("account is present before any write credential is selected")
                .containsOnly("person");
        assertThat(fixture.needs)
                .extracting(need -> need.need().function())
                .as("each act has its own credential need")
                .containsExactly("comment", "thread-resolve", "thread-open");
    }

    @Test
    void anItemNotReleasedIsNeverHandedToItsPlace() {
        final Fixture fixture = new Fixture();
        for (final HeldState state :
                List.of(
                        HeldState.UNDECIDED,
                        HeldState.REFUSED,
                        HeldState.LAPSED,
                        HeldState.DELIVERED,
                        HeldState.OUTCOME_UNKNOWN)) {
            fixture.holds.add(held(state.name().toLowerCase(), PLACE, state, null, null));
        }
        fixture.holds.add(held("waiting", PLACE, HeldState.RETRY, null, START.plusSeconds(1)));
        fixture.holds.add(held("refused", PLACE, HeldState.NOT_DELIVERED, "TooLong", null));
        // A hold that lists more than it should is still not obeyed.
        fixture.holds.everything = true;

        assertThat(fixture.sender().send()).as("items written").isZero();
        assertThat(fixture.place.written).as("items handed to the place").isEmpty();
        assertThat(fixture.holds.marks).as("items marked").isEmpty();
    }

    @Test
    void aHeldCommentOfATaskWhoseRecordNoLongerReadsIsNeverSent() {
        // The right is asked anew for every kind before a credential is lent, not for a resolve
        // alone.
        final Fixture fixture = new Fixture();
        fixture.holds.add(
                held(
                        "c",
                        PLACE,
                        HeldState.RELEASED,
                        new org.fuin.porelo.gate.review.ReviewComment(
                                new org.fuin.porelo.gate.review.LineAnchor(
                                        "src/Cart.java",
                                        org.fuin.porelo.gate.review.Side.NEW,
                                        3,
                                        3),
                                new Body("said c"),
                                null)));
        fixture.role.unreadable.add(TASK);

        assertThatThrownBy(() -> fixture.sender().send())
                .as("the pass says the item failed before its write")
                .isInstanceOf(IllegalStateException.class);

        assertThat(fixture.place.written).as("nothing handed to the place").isEmpty();
        assertThat(fixture.role.lent).as("no credential lent").isZero();
        assertThat(fixture.holds.state("c")).as("still due").isEqualTo(HeldState.RELEASED);
    }

    @Test
    void aHeldReplyOfATaskThatLostTheRightIsRefusedUnsent() {
        final Fixture fixture = new Fixture();
        fixture.holds.add(held("r", PLACE, HeldState.RELEASED, null, null));
        fixture.role.withdrawn.add(TASK);

        assertThat(fixture.sender().send()).as("written").isZero();

        assertThat(fixture.place.written).as("nothing handed to the place").isEmpty();
        assertThat(fixture.role.lent).as("no credential lent").isZero();
        assertThat(fixture.holds.items.get("r").reason())
                .as("refused for the right it lost")
                .isEqualTo(RunIntake.MAY_NOT_REPLY);
    }

    @Test
    void aReleasedItemIsWrittenOnceAndASecondPassWritesNothing() {
        final Fixture fixture = new Fixture();
        final Held released = fixture.holds.add(held("a", PLACE, HeldState.RELEASED, null, null));

        assertThat(fixture.sender().send()).as("items written in the first pass").isEqualTo(1);
        assertThat(fixture.sender().send()).as("items written in the second pass").isZero();

        assertThat(fixture.place.written)
                .as("what the place was handed, against the item's own commit")
                .containsExactly(new Write(released, ENTRY));
        assertThat(fixture.holds.state("a")).as("the item's state").isEqualTo(HeldState.DELIVERED);
    }

    @Test
    void anEditedItemIsSentAsTheChangedTextNeverTheOriginalUnderThePersonsAccount(
            @TempDir final java.nio.file.Path dir) throws Exception {
        final Fixture fixture = new Fixture();
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));
        final Run run =
                new Run(
                        PLACE,
                        new Pinned(
                                new Push(PROJECT, "app", "review-1", COMMIT, null, "0123456789ab"),
                                null),
                        journal.startRun(TASK, PLACE));
        final Held held =
                journal.hold(
                        run,
                        TASK,
                        Direction.OUTGOING,
                        new ReviewReply("t-1", new Body("the agent's words")),
                        null,
                        null);
        final Held edited =
                journal.edit(TASK, held.id(), held.digest(), new Body("the person's words"));

        assertThat(fixture.sender(journal).send()).as("sent before the release").isZero();
        journal.decide(TASK, held.id(), edited.digest(), Decision.RELEASE);
        assertThat(fixture.sender(journal).send()).as("sent once released").isEqualTo(1);

        assertThat(fixture.place.written)
                .as("what the place was handed")
                .extracting(write -> write.held().item())
                .containsExactly(new ReviewReply("t-1", new Body("the person's words")));
        assertThat(fixture.needs)
                .as("the account it was written with")
                .extracting(need -> need.need().account())
                .containsExactly("person");
        assertThat(journal.find(TASK, held.id()))
                .as("the delivered item")
                .hasValueSatisfying(
                        now ->
                                assertThat(now)
                                        .extracting(Held::state, Held::edited)
                                        .containsExactly(HeldState.DELIVERED, true));
    }

    @Test
    void aRateLimitedItemIsWrittenAgainOnlyAfterItsTime() {
        final Fixture fixture = new Fixture();
        fixture.holds.add(held("a", PLACE, HeldState.RELEASED, null, null));
        fixture.place.answer("a", new WriteOutcome.RateLimited(Duration.ofSeconds(60)));
        fixture.place.answer("a", new WriteOutcome.Delivered("t-1"));

        fixture.sender().send();

        assertThat(fixture.holds.state("a"))
                .as("the state after the limit")
                .isEqualTo(HeldState.RETRY);
        assertThat(fixture.holds.get("a").retryAt())
                .as("the retry time")
                .isEqualTo(START.plusSeconds(60));

        fixture.now = START.plusSeconds(59);
        assertThat(fixture.sender().send()).as("items written before the retry time").isZero();

        fixture.now = START.plusSeconds(60);
        assertThat(fixture.sender().send()).as("items written at the retry time").isEqualTo(1);
        assertThat(fixture.place.written).as("writes of the item").hasSize(2);
        assertThat(fixture.holds.state("a"))
                .as("the state after the retry")
                .isEqualTo(HeldState.DELIVERED);
    }

    @Test
    void anUnknownOutcomeOrAFailedWriteIsMarkedSoAndNeverSentAgain() {
        final Fixture fixture = new Fixture();
        fixture.holds.add(held("unknown", PLACE, HeldState.RELEASED, null, null));
        fixture.holds.add(held("thrown", PLACE, HeldState.RELEASED, null, null));
        fixture.holds.add(held("next", PLACE, HeldState.RELEASED, null, null));
        fixture.place.answer("unknown", new WriteOutcome.OutcomeUnknown());
        fixture.place.failing.add("thrown");

        assertThat(fixture.sender().send()).as("items handed over").isEqualTo(3);
        fixture.now = START.plus(Duration.ofDays(1));
        assertThat(fixture.sender().send()).as("items handed over a day later").isZero();

        assertThat(fixture.holds.state("unknown"))
                .as("an item whose place gave no answer")
                .isEqualTo(HeldState.OUTCOME_UNKNOWN);
        assertThat(fixture.holds.state("thrown"))
                .as("an item whose write failed, which may have gone out")
                .isEqualTo(HeldState.OUTCOME_UNKNOWN);
        assertThat(fixture.holds.state("next"))
                .as("the item after them")
                .isEqualTo(HeldState.DELIVERED);
        assertThat(fixture.place.written).as("writes in both passes").hasSize(3);
    }

    @Test
    void aMissingPlaceIsMarkedWithItsReasonAndTheNextItemStillGoes() {
        final Fixture fixture = new Fixture();
        fixture.holds.add(held("gone", GONE_PLACE, HeldState.RELEASED, null, null));
        fixture.holds.add(held("goes", PLACE, HeldState.RELEASED, null, null));

        assertThat(fixture.sender().send()).as("items written").isEqualTo(1);

        assertThat(fixture.holds.get("gone"))
                .as("the item whose place cannot be found")
                .extracting(Held::state, Held::reason)
                .containsExactly(HeldState.NOT_DELIVERED, "PlaceUnreachable");
        assertThat(fixture.holds.state("goes"))
                .as("the item after it")
                .isEqualTo(HeldState.DELIVERED);
    }

    @Test
    void aCredentialThatCannotBeLentKeepsTheItemDueLetsTheOthersGoAndIsThrownAfterThePass() {
        final Fixture fixture = new Fixture();
        fixture.holds.add(held("no entry", OTHER_PLACE, HeldState.RELEASED, null, null));
        fixture.holds.add(held("no token", EMPTY_PLACE, HeldState.RELEASED, null, null));
        fixture.holds.add(held("goes", PLACE, HeldState.RELEASED, null, null));
        fixture.role.missing.add(OTHER_PLACE);
        fixture.lent =
                entry -> {
                    if (entry.equals(EMPTY_ENTRY)) {
                        throw new PlaceUnreadable(
                                PlaceUnreadable.Reason.MISSING_FORGE_TOKEN,
                                "no token in the vault");
                    }
                    return new ForgeCredential(entry, "secret");
                };

        assertThatThrownBy(() -> fixture.sender().send())
                .as("the pass with a role and a vault that could not lend")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("stays due");

        assertThat(fixture.holds.get("no entry"))
                .as("the item whose account has no entry, never marked")
                .extracting(Held::state, Held::reason)
                .containsExactly(HeldState.RELEASED, null);
        assertThat(fixture.holds.get("no token"))
                .as("the item whose token the vault lacks, never marked")
                .extracting(Held::state, Held::reason)
                .containsExactly(HeldState.RELEASED, null);
        assertThat(fixture.holds.state("goes"))
                .as("the item after them")
                .isEqualTo(HeldState.DELIVERED);
        assertThat(fixture.place.written)
                .as("what the place was handed")
                .extracting(write -> write.held().id())
                .containsExactly("goes");
        assertThat(fixture.holds.sent).as("items recorded as being sent").containsExactly("goes");
    }

    @Test
    void aFailureToLendNamesItsClassAndNeverCarriesItsMessage() {
        final String secret = "ghp-planted-9c1e";
        for (final Lent failing :
                List.<Lent>of(
                        entry -> {
                            throw new PlaceUnreadable(
                                    PlaceUnreadable.Reason.MISSING_FORGE_TOKEN, "held " + secret);
                        },
                        entry -> {
                            throw new IllegalStateException("vault said " + secret);
                        })) {
            final Fixture fixture = new Fixture();
            fixture.holds.add(held("a", PLACE, HeldState.RELEASED, null, null));
            fixture.lent = failing;

            final Throwable thrown = catchThrowable(() -> fixture.sender().send());

            assertThat(thrown).as("the pass's failure").isInstanceOf(IllegalStateException.class);
            final java.io.StringWriter trace = new java.io.StringWriter();
            thrown.printStackTrace(new java.io.PrintWriter(trace));
            assertThat(trace.toString())
                    .as("the failure as a log would print it, causes included")
                    .doesNotContain(secret);
            assertThat(thrown.getMessage())
                    .as("the failure names what was thrown")
                    .containsAnyOf(
                            PlaceUnreadable.class.getSimpleName(),
                            IllegalStateException.class.getSimpleName());
        }
    }

    @Test
    void aRetryTimeCountsFromTheAnswerWhenTheWriteTakesTime() {
        final Fixture fixture = new Fixture();
        fixture.holds.add(held("a", PLACE, HeldState.RELEASED, null, null));
        fixture.place.answer("a", new WriteOutcome.RateLimited(Duration.ofSeconds(30)));
        fixture.place.during = () -> fixture.now = fixture.now.plusSeconds(10);

        fixture.sender().send();

        assertThat(fixture.holds.get("a").retryAt())
                .as("thirty seconds from the answer, which came ten seconds into the pass")
                .isEqualTo(START.plusSeconds(40));
    }

    @Test
    void anItemWhoseRetryTimePassesDuringThePassIsWrittenInIt() {
        final Fixture fixture = new Fixture();
        fixture.holds.add(held("slow", PLACE, HeldState.RELEASED, null, null));
        fixture.holds.add(held("waiting", PLACE, HeldState.RETRY, null, START.plusSeconds(5)));
        // The hold lists both, as one read a moment later would.
        fixture.holds.everything = true;
        fixture.place.during = () -> fixture.now = fixture.now.plusSeconds(10);

        assertThat(fixture.sender().send()).as("items written").isEqualTo(2);
        assertThat(fixture.holds.state("waiting"))
                .as("the item due by the time its turn came")
                .isEqualTo(HeldState.DELIVERED);
    }

    @Test
    void aFailureBeforeTheWriteKeepsTheItemDueLetsTheOthersGoAndIsThrownAfterThePass() {
        final Fixture fixture = new Fixture();
        fixture.holds.add(held("broken", OTHER_PLACE, HeldState.RELEASED, null, null));
        fixture.holds.add(held("goes", PLACE, HeldState.RELEASED, null, null));
        fixture.places.broken.add(OTHER_PLACE);

        assertThatThrownBy(() -> fixture.sender().send())
                .as("the pass with a broken lookup")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("broken");

        assertThat(fixture.holds.state("broken"))
                .as("the item nothing was sent for")
                .isEqualTo(HeldState.RELEASED);
        assertThat(fixture.holds.state("goes"))
                .as("the item after it")
                .isEqualTo(HeldState.DELIVERED);
    }

    @Test
    void anItemWhoseMarkFailsAfterTheWriteIsNeverSentAgain() {
        final Fixture fixture = new Fixture();
        fixture.holds.add(held("a", PLACE, HeldState.RELEASED, null, null));
        fixture.holds.add(held("b", PLACE, HeldState.RELEASED, null, null));
        fixture.holds.failingMark.add("a");

        assertThatThrownBy(() -> fixture.sender().send())
                .as("the pass whose mark failed")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("could not be marked");
        fixture.holds.failingMark.clear();
        fixture.now = START.plus(Duration.ofDays(1));
        assertThat(fixture.sender().send()).as("items written a day later").isZero();

        assertThat(fixture.holds.state("a"))
                .as("the item whose answer was not marked, shown to the owner by the next pass")
                .isEqualTo(HeldState.OUTCOME_UNKNOWN);
        assertThat(fixture.holds.state("b")).as("the item after it").isEqualTo(HeldState.DELIVERED);
        assertThat(fixture.place.written)
                .as("writes in both passes")
                .extracting(write -> write.held().id())
                .containsExactly("a", "b");
    }

    // Harm: one item that cannot be marked keeps every later one from going out.
    @Test
    void anItemLeftBeingSentThatCannotBeMarkedKeepsNoOtherFromGoing() {
        final Fixture fixture = new Fixture();
        fixture.holds.add(held("left", PLACE, HeldState.SENDING, null, null));
        fixture.holds.add(held("goes", PLACE, HeldState.RELEASED, null, null));
        fixture.holds.failingMark.add("left");

        assertThatThrownBy(() -> fixture.sender().send())
                .as("the pass that could not mark what was left")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("left");

        assertThat(fixture.holds.state("goes")).as("the other").isEqualTo(HeldState.DELIVERED);
        assertThat(fixture.place.written)
                .as("writes")
                .extracting(write -> write.held().id())
                .containsExactly("goes");
    }

    @Test
    void anItemThatCannotBeRecordedAsSentStaysDueAndIsNotWritten() {
        final Fixture fixture = new Fixture();
        fixture.holds.add(held("a", PLACE, HeldState.RELEASED, null, null));
        fixture.holds.add(held("b", PLACE, HeldState.RELEASED, null, null));
        fixture.holds.failingSending.add("a");

        assertThatThrownBy(() -> fixture.sender().send())
                .as("the pass whose record of sending failed")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("stays due");

        assertThat(fixture.holds.state("a"))
                .as("the item never recorded as sent")
                .isEqualTo(HeldState.RELEASED);
        assertThat(fixture.holds.state("b")).as("the item after it").isEqualTo(HeldState.DELIVERED);
        assertThat(fixture.place.written)
                .as("writes in the failed pass")
                .extracting(write -> write.held().id())
                .containsExactly("b");

        fixture.holds.failingSending.clear();
        assertThat(fixture.sender().send()).as("items written in the next pass").isEqualTo(1);
        assertThat(fixture.holds.state("a"))
                .as("the item once recorded and written")
                .isEqualTo(HeldState.DELIVERED);
    }

    @Test
    void anItemTheRuleReleasedIsNotSentOnceItsProjectIsNoLongerOnline() {
        // Tightened after the release: what went at once only because the project was online
        // never goes once it is not.
        for (final SecurityClass tightened :
                List.of(SecurityClass.GUARDED, SecurityClass.OFFLINE)) {
            final Fixture fixture = new Fixture();
            fixture.holds.add(byRule("r"));
            fixture.classes.put(PROJECT, tightened);

            assertThat(fixture.sender().send()).as("written, " + tightened).isZero();

            assertThat(fixture.place.written).as("handed to the place, " + tightened).isEmpty();
            assertThat(fixture.role.lent).as("credentials lent, " + tightened).isZero();
            assertThat(fixture.holds.get("r"))
                    .as("marked not delivered with the reason, " + tightened)
                    .satisfies(
                            held -> {
                                assertThat(held.state())
                                        .as("its state")
                                        .isEqualTo(HeldState.NOT_DELIVERED);
                                assertThat(held.reason())
                                        .as("its reason")
                                        .isEqualTo(ReleasedSender.NO_LONGER_AT_ONCE)
                                        .isEqualTo(
                                                "intake: the project's class no longer lets it go"
                                                        + " at once");
                            });
            assertThat(fixture.classesAsked)
                    .as("the class asked, of the project the rule judged")
                    .containsExactly(PROJECT);
            assertThat(fixture.tasksAsked)
                    .as("and of the task that submitted it")
                    .containsExactly(TASK);
        }
    }

    @Test
    void anItemTheRuleReleasedIsSentWhileItsProjectIsStillOnline() {
        final Fixture fixture = new Fixture();
        fixture.holds.add(byRule("r"));
        fixture.classes.put(PROJECT, SecurityClass.ONLINE);

        assertThat(fixture.sender().send()).as("written").isEqualTo(1);

        assertThat(fixture.holds.state("r")).as("its state").isEqualTo(HeldState.DELIVERED);
        assertThat(fixture.classesAsked).as("the class asked anew").containsExactly(PROJECT);
    }

    @Test
    void anItemTheOwnerReleasedIsSentWhateverTheClassSaysNow() {
        final Fixture fixture = new Fixture();
        fixture.holds.add(held("o", PLACE, HeldState.UNDECIDED, null, null).releasedByOwner());
        fixture.classes.put(PROJECT, SecurityClass.GUARDED);

        assertThat(fixture.sender().send()).as("written").isEqualTo(1);

        assertThat(fixture.holds.state("o")).as("its state").isEqualTo(HeldState.DELIVERED);
        assertThat(fixture.classesAsked).as("no class asked").isEmpty();
    }

    // Harm: a person released a comment, the forge was away, and nothing ever told them.
    @Test
    void anItemTheOwnerReleasedThatFailsBeforeItsWriteComesBackAtOnceWithItsReason() {
        final Map<String, Lent> failing =
                Map.of(
                        "Unreachable",
                        entry -> {
                            throw new PlaceUnreadable(
                                    PlaceUnreadable.Reason.UNREACHABLE, "planted-7f3a");
                        },
                        "MissingForgeToken: the vault is locked or lends no token for this forge",
                        entry -> {
                            throw new PlaceUnreadable(
                                    PlaceUnreadable.Reason.MISSING_FORGE_TOKEN, "planted-7f3a");
                        },
                        "NotSent: porelod could not read what it needs for it"
                                + " (IllegalStateException)",
                        entry -> {
                            throw new IllegalStateException("planted-7f3a");
                        });
        failing.forEach(
                (reason, lent) -> {
                    final Fixture fixture = new Fixture();
                    fixture.holds.add(owners("o"));
                    fixture.lent = lent;

                    assertThat(fixture.sender().send()).as("written").isZero();
                    fixture.now = START.plus(Duration.ofDays(1));
                    assertThat(fixture.sender().send()).as("a day later").isZero();

                    assertThat(fixture.holds.get("o"))
                            .extracting(Held::state, Held::reason)
                            .containsExactly(HeldState.NOT_DELIVERED, reason);
                    assertThat(fixture.place.written).as("handed to the place").isEmpty();
                });
    }

    @Test
    void anItemTheOwnerReleasedComesBackFromARateLimitAndOneTheRuleReleasedWaitsItOut() {
        final Fixture fixture = new Fixture();
        fixture.holds.add(owners("o"));
        fixture.holds.add(byRule("r"));
        fixture.classes.put(PROJECT, SecurityClass.ONLINE);
        fixture.place.answer("o", new WriteOutcome.RateLimited(Duration.ofSeconds(60)));
        fixture.place.answer("r", new WriteOutcome.RateLimited(Duration.ofSeconds(60)));

        fixture.sender().send();

        assertThat(fixture.holds.get("o"))
                .extracting(Held::state, Held::reason)
                .containsExactly(
                        HeldState.NOT_DELIVERED, "RateLimited: the forge asks to wait 60 seconds");
        assertThat(fixture.holds.state("r")).isEqualTo(HeldState.RETRY);
    }

    @Test
    void anItemTheRuleReleasedStaysDueWhileTheForgeIsAway() {
        final Fixture fixture = new Fixture();
        fixture.holds.add(byRule("r"));
        fixture.classes.put(PROJECT, SecurityClass.ONLINE);
        fixture.lent =
                entry -> {
                    throw new PlaceUnreadable(PlaceUnreadable.Reason.UNREACHABLE, "away");
                };

        assertThatThrownBy(() -> fixture.sender().send()).hasMessageContaining("stays due");

        assertThat(fixture.holds.state("r")).isEqualTo(HeldState.RELEASED);
    }

    @Test
    void anItemTheRuleReleasedWhoseClassCannotBeReadStaysDueAndThePassSaysSo() {
        // Fail closed: a class that cannot be read sends nothing unheld, and keeps no other back.
        final Fixture fixture = new Fixture();
        fixture.holds.add(byRule("r"));
        fixture.holds.add(held("o", PLACE, HeldState.UNDECIDED, null, null).releasedByOwner());

        assertThatThrownBy(() -> fixture.sender().send())
                .as("the pass")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("The released item r ")
                .hasMessageContaining("class cannot be read");

        assertThat(fixture.holds.state("r")).as("still due").isEqualTo(HeldState.RELEASED);
        assertThat(fixture.place.written)
                .as("handed to the place")
                .extracting(write -> write.held().id())
                .containsExactly("o");
    }

    // Stand-ins ---------------------------------------------------------------------------------

    /** An item the owner account released. */
    private static Held owners(final String id) {
        return held(id, PLACE, HeldState.UNDECIDED, null, null).releasedByOwner();
    }

    /** An item the holding rule released, judging {@link #PROJECT}. */
    private static Held byRule(final String id) {
        return held(id, PLACE, HeldState.UNDECIDED, null, null).releasedByRule(PROJECT);
    }

    private static Held held(
            final String id, final String place, final HeldState state, final ReviewItem item) {
        return held(id, place, state, null, null, item);
    }

    private static Held held(
            final String id,
            final String place,
            final HeldState state,
            final @Nullable String reason,
            final @Nullable Instant retryAt) {
        return held(
                id, place, state, reason, retryAt, new ReviewReply("t-1", new Body("said " + id)));
    }

    private static Held held(
            final String id,
            final String place,
            final HeldState state,
            final @Nullable String reason,
            final @Nullable Instant retryAt,
            final ReviewItem item) {
        return new Held(
                id,
                Direction.OUTGOING,
                TASK,
                1,
                place,
                COMMIT,
                item,
                null,
                HoldJournal.digest(item, place, COMMIT),
                START.minusSeconds(60),
                state,
                reason,
                retryAt);
    }

    /** One write as the place was handed it. */
    private record Write(Held held, String entry) {}

    /** Credentials lent for an entry. */
    @FunctionalInterface
    private interface Lent {

        ForgeCredential lend(String entry) throws PlaceUnreadable;
    }

    private static final class Fixture {

        final MemoryHolds holds = new MemoryHolds(() -> this.now);

        final FakePlace place = new FakePlace(PLACE);

        final FakePlaces places =
                new FakePlaces(place, new FakePlace(OTHER_PLACE), new FakePlace(EMPTY_PLACE));

        final FakeRole role = new FakeRole();

        Lent lent = entry -> new ForgeCredential(entry, "secret");

        /**
         * Each project's class as its file says; a project not here has a file that cannot be read.
         */
        final Map<String, SecurityClass> classes = new HashMap<>();

        final List<String> classesAsked = new ArrayList<>();

        final List<String> tasksAsked = new ArrayList<>();
        final List<org.fuin.porelo.gate.review.ReviewNeed> needs = new ArrayList<>();

        Instant now = START;

        ReleasedSender sender() {
            return sender(holds);
        }

        ReleasedSender sender(final ReviewHolds from) {
            final Clock clock =
                    new Clock() {
                        @Override
                        public ZoneId getZone() {
                            return ZoneOffset.UTC;
                        }

                        @Override
                        public Clock withZone(final ZoneId zone) {
                            return this;
                        }

                        @Override
                        public Instant instant() {
                            return now;
                        }
                    };
            return new ReleasedSender(
                    from,
                    places,
                    role,
                    need -> {
                        needs.add(need);
                        return lent.lend(ReviewStandIns.id(need));
                    },
                    clock,
                    (project, task) -> {
                        classesAsked.add(project);
                        tasksAsked.add(task);
                        final SecurityClass known = classes.get(project);
                        if (known == null) {
                            throw new IllegalStateException("no project file");
                        }
                        return known;
                    },
                    lookupTask -> "uc");
        }
    }

    /** Held items in memory, due and marked as the contract says. */
    private static final class MemoryHolds implements ReviewHolds {

        final Map<String, Held> items = new LinkedHashMap<>();

        final List<String> marks = new ArrayList<>();

        final List<String> sent = new ArrayList<>();

        final Set<String> failingSending = new HashSet<>();

        final Set<String> failingMark = new HashSet<>();

        final Supplier<Instant> clock;

        boolean everything;

        MemoryHolds(final Supplier<Instant> clock) {
            this.clock = clock;
        }

        @Override
        public Held sending(final String task, final String id) {
            final Held held = items.get(id);
            if (failingSending.contains(id)) {
                throw new IllegalStateException("the journal could not be written");
            }
            if (held == null
                    || !task.equals(held.task())
                    || !(held.state() == HeldState.RELEASED
                            || held.state() == HeldState.RETRY
                                    && !held.retryAt().isAfter(clock.get()))) {
                throw new IllegalStateException("not a due item: " + id);
            }
            sent.add(id);
            final Held sending = held.in(HeldState.SENDING, null, null);
            items.put(id, sending);
            return sending;
        }

        @Override
        public List<Held> unanswered() {
            return items.values().stream()
                    .filter(held -> held.state() == HeldState.SENDING)
                    .toList();
        }

        Held add(final Held held) {
            items.put(held.id(), held);
            return held;
        }

        Held get(final String id) {
            return items.get(id);
        }

        HeldState state(final String id) {
            return items.get(id).state();
        }

        @Override
        public List<Held> due(final Instant now) {
            return items.values().stream()
                    .filter(
                            held ->
                                    everything
                                            || held.state() == HeldState.RELEASED
                                            || held.state() == HeldState.RETRY
                                                    && !held.retryAt().isAfter(now))
                    .toList();
        }

        @Override
        public void mark(
                final String task, final String id, final WriteOutcome outcome, final Instant now) {
            final Held held = items.get(id);
            if (failingMark.contains(id)) {
                throw new IllegalStateException("the journal could not be written");
            }
            final boolean neverSent =
                    held != null
                            && (held.state() == HeldState.RELEASED
                                    || held.state() == HeldState.RETRY);
            // As the journal: an item being sent takes any answer, one never sent only a refusal.
            if (held == null
                    || !task.equals(held.task())
                    || !(held.state() == HeldState.SENDING
                            || neverSent && outcome instanceof WriteOutcome.Refused)) {
                throw new IllegalStateException("not an item that takes this answer: " + id);
            }
            marks.add(id);
            items.put(
                    id,
                    switch (outcome) {
                        case WriteOutcome.Delivered delivered ->
                                held.in(HeldState.DELIVERED, null, null);
                        case WriteOutcome.Refused refused ->
                                held.in(HeldState.NOT_DELIVERED, refused.reason(), null);
                        case WriteOutcome.RateLimited limited ->
                                held.in(HeldState.RETRY, null, now.plus(limited.retryAfter()));
                        case WriteOutcome.OutcomeUnknown unknown ->
                                held.in(HeldState.OUTCOME_UNKNOWN, null, null);
                    });
        }

        @Override
        public int startRun(final String task, final String place) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Held hold(
                final Run run,
                final String task,
                final Direction direction,
                final ReviewItem item,
                final @Nullable Kept received,
                final @Nullable String rule) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Held> incoming(
                final String task, final String place, final String received) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Held> undecided(final @Nullable String task) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Held> find(final String task, final String id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Held decide(
                final String task, final String id, final String digest, final Decision decision) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int count(final String task) {
            throw new UnsupportedOperationException();
        }
    }

    /** A place that records what it was handed and answers scripted outcomes, else delivered. */
    private static final class FakePlace implements ReviewPlace {

        final String name;

        final List<Write> written = new ArrayList<>();

        final Map<String, Deque<WriteOutcome>> answers = new HashMap<>();

        final Set<String> failing = new HashSet<>();

        Runnable during = () -> {};

        FakePlace(final String name) {
            this.name = name;
        }

        void answer(final String id, final WriteOutcome outcome) {
            answers.computeIfAbsent(id, key -> new ArrayDeque<>()).add(outcome);
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public WriteOutcome write(final Held held, final ForgeCredential credential) {
            written.add(new Write(held, credential.entry()));
            during.run();
            if (failing.contains(held.id())) {
                throw new IllegalStateException("the connection broke mid-write");
            }
            final Deque<WriteOutcome> scripted = answers.get(held.id());
            return scripted == null || scripted.isEmpty()
                    ? new WriteOutcome.Delivered("t-1")
                    : scripted.poll();
        }

        @Override
        public Pinned pin(final String task) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Conversation conversation(final Pinned pinned, final ForgeCredential credential) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<byte[]> pages(final Pinned pinned, final Conversation conversation) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CommentReading reading() {
            throw new UnsupportedOperationException();
        }
    }

    /** Fixed places; a broken one throws on its lookup. */
    private static final class FakePlaces implements ReviewPlaces {

        final Map<String, ReviewPlace> known = new HashMap<>();

        final Set<String> broken = new HashSet<>();

        FakePlaces(final ReviewPlace... places) {
            for (final ReviewPlace place : places) {
                known.put(place.name(), place);
            }
        }

        @Override
        public Optional<ReviewPlace> named(
                final String name, final String task, final String project) {
            if (broken.contains(name)) {
                throw new IllegalStateException("the forge file is broken");
            }
            return Optional.ofNullable(known.get(name));
        }
    }

    /** One posting entry for every place, another for the empty one, none for the missing ones. */
    private static final class FakeRole implements TaskRights {

        final Set<String> missing = new HashSet<>();

        /** The tasks whose record no longer reads, as the recorded rights answer them. */
        final Set<String> unreadable = new HashSet<>();

        /** The tasks that hold no right any more. */
        final Set<String> withdrawn = new HashSet<>();

        int lent;

        private boolean may(final String task) {
            if (unreadable.contains(task)) {
                throw new IllegalStateException("task " + task + " recorded no parts");
            }
            return !withdrawn.contains(task);
        }

        @Override
        public org.fuin.porelo.gate.review.ReviewNeed postingNeed(
                final String task,
                final ReviewPlace place,
                final String function,
                final @org.jspecify.annotations.Nullable String account)
                throws PlaceUnreadable {
            lent++;
            if (missing.contains(place.name())) {
                throw new PlaceUnreadable(
                        PlaceUnreadable.Reason.MISSING_FORGE_TOKEN, "no entry for the account");
            }
            return ReviewStandIns.need(
                            null,
                            place.name().equals(EMPTY_PLACE)
                                    ? "https://empty.example/team/repo/pull/1"
                                    : "https://review.example/team/repo/pull/1",
                            function)
                    .asAccount(account == null ? "person" : account);
        }

        @Override
        public TaskParts parts(final String task) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean mayPush(final String task) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Producer postingAccount(final String task, final ReviewPlace place) {
            throw new UnsupportedOperationException(
                    "the sender obtains the account through postingNeed");
        }

        @Override
        public boolean mayOpenThread(final String task, final ReviewPlace place) {
            return may(task);
        }

        @Override
        public boolean mayReply(final String task, final ReviewPlace place) {
            return may(task);
        }

        @Override
        public boolean mayResolve(final String task, final ReviewPlace place) {
            return may(task);
        }

        @Override
        public boolean mayReject(final String task, final ReviewPlace place) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean mayPin(final String task, final String head) {
            throw new UnsupportedOperationException();
        }
    }
}
