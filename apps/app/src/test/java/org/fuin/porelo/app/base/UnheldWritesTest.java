package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.app.gate.CommentIntake;
import org.fuin.porelo.app.gate.HoldingRule;
import org.fuin.porelo.app.gate.TaskWrites;
import org.fuin.porelo.app.gate.UnheldWrites;
import org.fuin.porelo.gate.review.Body;
import org.fuin.porelo.gate.review.Decision;
import org.fuin.porelo.gate.review.Direction;
import org.fuin.porelo.gate.review.Held;
import org.fuin.porelo.gate.review.HeldState;
import org.fuin.porelo.gate.review.HoldJournal;
import org.fuin.porelo.gate.review.HoldRefused;
import org.fuin.porelo.gate.review.Kept;
import org.fuin.porelo.gate.review.LineAnchor;
import org.fuin.porelo.gate.review.Pinned;
import org.fuin.porelo.gate.review.ProfileRefused;
import org.fuin.porelo.gate.review.PullRequestFacts;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.fuin.porelo.gate.review.PullRequestState;
import org.fuin.porelo.gate.review.Push;
import org.fuin.porelo.gate.review.Releaser;
import org.fuin.porelo.gate.review.ReviewComment;
import org.fuin.porelo.gate.review.ReviewHolds;
import org.fuin.porelo.gate.review.ReviewItem;
import org.fuin.porelo.gate.review.ReviewReply;
import org.fuin.porelo.gate.review.Run;
import org.fuin.porelo.gate.review.Side;
import org.fuin.porelo.gate.review.WriteOutcome;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Guards how an item that waits for nobody goes: toward an online pull request it is journaled
 * released by the rule in one entry and is never undecided, so the owner account never sees it
 * waiting; at a gate push it touches no hold at all.
 */
class UnheldWritesTest {

    private static final String TASK = "porelo-uc_shop-2";

    private static final Push PINNED =
            new Push("uc", "shop", "shop-2", "a".repeat(40), "b".repeat(40), "c".repeat(64));

    private static final String GATE_PUSH = "uc/shop/shop-2";

    private static final PullRequestRef REF =
            PullRequestRef.of(URI.create("https://forge.example/uc/shop/pull/7"));

    private static final String PULL_REQUEST = REF.url().toString();

    private static final PullRequestFacts FACTS =
            new PullRequestFacts(
                    REF,
                    "https://forge.example/uc/shop",
                    PINNED.head(),
                    "f".repeat(40),
                    "f".repeat(40),
                    PullRequestState.OPEN,
                    false,
                    null,
                    null,
                    null,
                    null);

    private static final ReviewComment COMMENT =
            new ReviewComment(
                    new LineAnchor("src/Shop.java", Side.NEW, 3, 5), new Body("echo marker"), null);

    private static final ReviewReply REPLY = new ReviewReply("t-1", new Body("ok"));

    @TempDir Path dir;

    private HoldJournal journal;

    private Watched holds;

    private int passes;

    private final List<org.fuin.porelo.contracts.http.Caller> recordedBy = new ArrayList<>();

    private UnheldWrites writes;

    @BeforeEach
    void wire() {
        journal = new HoldJournal(dir.resolve("holds"));
        holds = new Watched(journal);
        writes =
                new UnheldWrites(
                        new CommentIntake(
                                new ReviewStandIns.Check(),
                                new ReviewStandIns.Store(),
                                new Allowed()),
                        holds,
                        () -> {
                            passes++;
                            holds.look("the sending pass");
                        },
                        (kind, project, task, detail, by) -> recordedBy.add(by));
    }

    @Test
    void anItemTowardAnOnlinePullRequestIsReleasedByTheRuleAndNeverUndecided() throws Exception {
        final Run run = new Run(PULL_REQUEST, new Pinned(PINNED, FACTS), 1);
        journal.startRun(TASK, PULL_REQUEST);

        writes.write(HoldingRule.Way.FORGE, run, TASK, List.of(COMMENT, REPLY), false);

        assertThat(holds.calls)
                .as("each item journaled released by the rule, never held undecided and decided")
                .containsExactly("released", "released");
        assertThat(holds.undecidedSeen)
                .as("the owner account never sees one waiting, at any call")
                .isEmpty();
        assertThat(journal.undecided(null)).as("undecided after the write").isEmpty();
        assertThat(journal.due(Instant.now()))
                .as("both due for the one sending path, released by the rule")
                .hasSize(2)
                .allSatisfy(
                        held -> {
                            assertThat(held.state()).as("its state").isEqualTo(HeldState.RELEASED);
                            assertThat(held.releasedBy())
                                    .as("who released it")
                                    .isEqualTo(Releaser.RULE);
                            assertThat(held.ruleProject())
                                    .as("the project the rule judged")
                                    .isEqualTo(PINNED.project());
                        });
        assertThat(passes).as("one sending pass started").isEqualTo(1);
    }

    @Test
    void eachItemsEntryNamesTheTaskThatSentItInThatCall() throws Exception {
        final Run run = new Run(PULL_REQUEST, new Pinned(PINNED, FACTS), 1);
        journal.startRun(TASK, PULL_REQUEST);
        journal.startRun("porelo-uc_shop-3", PULL_REQUEST);

        writes.write(HoldingRule.Way.FORGE, run, TASK, List.of(COMMENT), false);
        writes.write(HoldingRule.Way.FORGE, run, "porelo-uc_shop-3", List.of(REPLY), false);

        assertThat(recordedBy)
                .as("the sender of each call, never one held over from an earlier submission")
                .containsExactly(
                        new org.fuin.porelo.contracts.http.Caller.Task("uc", TASK),
                        new org.fuin.porelo.contracts.http.Caller.Task("uc", "porelo-uc_shop-3"));
    }

    @Test
    void anItemOfARunStartedAgainIsRefusedAndNothingIsDue() {
        final Run run = new Run(PULL_REQUEST, new Pinned(PINNED, FACTS), 1);
        journal.startRun(TASK, PULL_REQUEST);
        journal.startRun(TASK, PULL_REQUEST);

        assertThatThrownBy(
                        () ->
                                writes.write(
                                        HoldingRule.Way.FORGE, run, TASK, List.of(COMMENT), false))
                .as("an item of a run already followed")
                .isInstanceOfSatisfying(
                        ProfileRefused.class,
                        ex ->
                                assertThat(ex.rule())
                                        .as("the rule")
                                        .isEqualTo(UnheldWrites.RUN_STARTED_AGAIN));
        assertThat(journal.due(Instant.now())).as("nothing due").isEmpty();
        assertThat(journal.undecided(null)).as("nothing undecided").isEmpty();
        assertThat(passes).as("no sending pass").isZero();
    }

    @Test
    void aCommentAtAGatePushTouchesNoHold() throws Exception {
        final Run run = new Run(GATE_PUSH, new Pinned(PINNED, null), 1);

        writes.write(HoldingRule.Way.THREADS, run, TASK, List.of(COMMENT), false);

        assertThat(holds.calls).as("no hold journal call").isEmpty();
        assertThat(dir.resolve("holds")).as("no journal written").doesNotExist();
    }

    /** Lets the task write every item at every push. */
    private static final class Allowed implements TaskWrites {

        @Override
        public boolean may(final String container, final Push push, final ReviewItem item) {
            return true;
        }

        @Override
        public boolean reads(final String container, final Push push) {
            return true;
        }
    }

    /**
     * Passes every call to a real journal, records the calls that put an item in a state, and notes
     * each time an item stood undecided after one.
     */
    private static final class Watched implements ReviewHolds {

        final List<String> calls = new ArrayList<>();

        final List<String> undecidedSeen = new ArrayList<>();

        private final HoldJournal journal;

        Watched(final HoldJournal journal) {
            this.journal = journal;
        }

        void look(final String after) {
            if (!journal.undecided(null).isEmpty()) {
                undecidedSeen.add(after);
            }
        }

        @Override
        public int startRun(final String task, final String place) {
            return journal.startRun(task, place);
        }

        @Override
        public Held hold(
                final Run run,
                final String task,
                final Direction direction,
                final ReviewItem item,
                final @Nullable Kept received,
                final @Nullable String rule) {
            final Held held = journal.hold(run, task, direction, item, received, rule);
            calls.add("hold " + held.state());
            look("a hold");
            return held;
        }

        @Override
        public Held holdReleased(final Run run, final String task, final ReviewItem item) {
            final Held held = journal.holdReleased(run, task, item);
            calls.add(held.state() == HeldState.RELEASED ? "released" : "released " + held.state());
            look("a release by the rule");
            return held;
        }

        @Override
        public Optional<Held> incoming(
                final String task, final String place, final String received) {
            return journal.incoming(task, place, received);
        }

        @Override
        public List<Held> undecided(final @Nullable String task) {
            return journal.undecided(task);
        }

        @Override
        public Optional<Held> find(final String task, final String id) {
            return journal.find(task, id);
        }

        @Override
        public Held decide(
                final String task, final String id, final String digest, final Decision decision)
                throws HoldRefused {
            calls.add("decide " + decision);
            return journal.decide(task, id, digest, decision);
        }

        @Override
        public List<Held> due(final Instant now) {
            return journal.due(now);
        }

        @Override
        public Held sending(final String task, final String id) {
            return journal.sending(task, id);
        }

        @Override
        public void mark(
                final String task, final String id, final WriteOutcome outcome, final Instant now) {
            journal.mark(task, id, outcome, now);
        }

        @Override
        public int count(final String task) {
            return journal.count(task);
        }
    }
}
