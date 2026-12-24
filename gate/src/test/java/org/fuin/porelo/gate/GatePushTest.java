package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.ReentrantLock;
import org.fuin.porelo.core.process.MemoryGroup;
import org.fuin.porelo.core.process.OwnMemory;
import org.fuin.porelo.core.process.PersonMemory;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Test for {@link GatePush} over a fake git, judge and upstream: the gate's push without a socket
 * or HTTP.
 */
class GatePushTest {

    private static final String REF = GitGate.INCOMING + "t";
    private static final String STAGE = GitGate.ARRIVING + "t";
    private static final String RESCUE = GitGate.RESCUES + "t";
    private static final String OLD = "1".repeat(40);
    private static final String NEW = "2".repeat(40);
    private static final String ZERO = GitHttpServer.ZERO;

    @TempDir Path dir;

    private Path mirror;
    private final FakeGit git = new FakeGit();
    private final List<String> heard = new ArrayList<>();
    private final ReentrantLock pushing = new ReentrantLock();

    @BeforeEach
    void mirror() {
        mirror = dir.resolve("mirror.git");
    }

    @Test
    void aJudgedPushMovesTheTasksRefOnlyOnceItIsJudgedPassedOnAndTold() throws Exception {
        git.refs.put(REF, OLD);
        git.receives.put(STAGE, NEW);

        final GatePush.Answer answer =
                push(
                                (old, commit) -> {
                                    heard.add("judged " + old + " " + commit + " " + tip(REF));
                                    return null;
                                },
                                upstream(null))
                        .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));

        assertThat(answer)
                .isEqualTo(new GatePush.Landed("report".getBytes(StandardCharsets.UTF_8)));
        assertThat(heard)
                .as("the task's ref still held the old commit while the push was judged")
                .containsExactly(
                        "judged " + OLD + " " + NEW + " " + OLD,
                        "passed " + REF + " " + NEW,
                        "taken " + NEW);
        assertThat(git.refs).containsEntry(REF, NEW).doesNotContainKey(STAGE);
        assertThat(pushing.isLocked()).as("the next push may come").isFalse();
    }

    @Test
    void receivePackWritesTheStagingRefAloneWhichIsShownToItAndItsAnswerNamesTheTasksRef()
            throws Exception {
        // Harm: receive-pack wrote the task's ref before its judge decided.
        git.refs.put(REF, OLD);
        git.receives.put(STAGE, NEW);
        git.answer = "000eunpack ok\n001eok " + STAGE + "\n0000";
        final Path body = body(command(REF));

        final GatePush.Answer answer =
                push((old, commit) -> null, null)
                        .push(receivePack(), body, commands(command(REF)), ok(REF));

        assertThat(new String(((GatePush.Landed) answer).response(), StandardCharsets.UTF_8))
                .isEqualTo("000eunpack ok\n001eok " + REF + "\n0000");
        assertThat(PktLine.commands(Files.readAllBytes(body)))
                .as("what receive-pack read")
                .singleElement()
                .satisfies(each -> assertThat(each[2]).isEqualTo(STAGE));
        assertThat(git.received)
                .containsExactly(
                        "--git-dir",
                        mirror.toString(),
                        "-c",
                        "receive.hideRefs=!" + STAGE,
                        "receive-pack",
                        "--stateless-rpc");
        assertThat(git.stagedAtReceive).as("set to the task's ref before").isEqualTo(OLD);
    }

    @Test
    void whatAnEndedGateLeftOnTheStagingRefIsSetBackBeforeReceivePack() throws Exception {
        // Harm: the next push was judged from work nobody had judged.
        git.refs.put(REF, OLD);
        git.refs.put(STAGE, "3".repeat(40));
        git.receives.put(STAGE, NEW);

        push(
                        (old, commit) -> {
                            heard.add("judged " + old + " " + commit);
                            return null;
                        },
                        null)
                .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));

        assertThat(git.stagedAtReceive).isEqualTo(OLD);
        assertThat(heard).containsExactly("judged " + OLD + " " + NEW, "taken " + NEW);
        assertThat(git.refs).containsEntry(REF, NEW);
    }

    @Test
    void aJudgedRefusalLeavesTheTasksRefAndPassesOnAndTellsNothing() throws Exception {
        git.refs.put(REF, OLD);
        git.receives.put(STAGE, NEW);

        final GatePush.Answer answer =
                push((old, commit) -> "unsigned", upstream(null))
                        .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));

        assertThat(answer).isEqualTo(new GatePush.Refused("unsigned"));
        assertThat(git.refs).containsEntry(REF, OLD).doesNotContainKey(STAGE);
        assertThat(heard).isEmpty();
    }

    @Test
    void aJudgeThatCannotJudgeRefusesAsForARefusal() throws Exception {
        git.refs.put(REF, OLD);
        git.receives.put(STAGE, NEW);

        final GatePush.Answer answer =
                push(
                                (old, commit) -> {
                                    throw new IOException("no key");
                                },
                                null)
                        .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));

        assertThat(answer)
                .isEqualTo(
                        new GatePush.Refused("commit " + NEW + " could not be judged; push again"));
        assertThat(git.refs).containsEntry(REF, OLD).doesNotContainKey(STAGE);
    }

    @Test
    void aJudgeThatFailsUncheckedLeavesTheTasksRefAndNamesNoInternals() throws Exception {
        // Harm: the unjudged commit stays, and the next push takes it for checked history.
        for (final Throwable failure :
                List.of(new GateException("git --git-dir /srv/x"), new StackOverflowError("x"))) {
            git.refs.put(REF, OLD);
            git.receives.put(STAGE, NEW);

            final GatePush.Answer answer =
                    push(
                                    (old, commit) -> {
                                        if (failure instanceof Error error) {
                                            throw error;
                                        }
                                        throw (RuntimeException) failure;
                                    },
                                    upstream(null))
                            .push(
                                    receivePack(),
                                    body(command(REF)),
                                    commands(command(REF)),
                                    ok(REF));

            assertThat(answer)
                    .isEqualTo(
                            new GatePush.Refused(
                                    "commit " + NEW + " could not be judged; push again"));
            assertThat(git.refs).containsEntry(REF, OLD).doesNotContainKey(STAGE);
        }
        assertThat(heard).as("nothing passed on or told").isEmpty();
    }

    @Test
    void anUpstreamThatRefusesLeavesTheJudgedTasksRefAndSaysItsWordsOnOneLine() throws Exception {
        git.refs.put(REF, OLD);
        git.receives.put(STAGE, NEW);

        final GatePush.Answer answer =
                push((old, commit) -> null, upstream("  protected\nbranch "))
                        .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));

        assertThat(answer).isEqualTo(new GatePush.Refused("protected branch"));
        assertThat(git.refs).containsEntry(REF, OLD).doesNotContainKey(STAGE);
        assertThat(heard).containsExactly("passed " + REF + " " + NEW);
    }

    @Test
    void anUnjudgedGatesUpstreamThatRefusesPutsTheRefBack() throws Exception {
        git.refs.put(REF, OLD);
        git.receives.put(REF, NEW);

        final GatePush.Answer answer =
                push(null, upstream("protected"))
                        .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));

        assertThat(answer).isEqualTo(new GatePush.Refused("protected"));
        assertThat(git.refs).containsEntry(REF, OLD);
    }

    @Test
    void aNewRefRefusedLeavesNoRef() throws Exception {
        git.receives.put(STAGE, NEW);
        final String[] create = {ZERO, NEW, REF};

        push((old, commit) -> "no", null)
                .push(receivePack(), body(create), commands(create), ok(REF));

        assertThat(git.refs).doesNotContainKey(REF).doesNotContainKey(STAGE);
    }

    @Test
    void aNewRefTakenIsCreatedOnlyWhereNoneStands() throws Exception {
        git.receives.put(STAGE, NEW);
        final String[] create = {ZERO, NEW, REF};
        // A ref that appears meanwhile, which a create must not replace.
        git.appearing.put(REF, OLD);

        final GatePush.Answer answer =
                push((old, commit) -> null, null)
                        .push(receivePack(), body(create), commands(create), ok(REF));

        assertThat(answer)
                .isEqualTo(
                        new GatePush.Refused(
                                "the task's ref moved while this push was judged; nothing was"
                                        + " taken - push again"));
        assertThat(git.refs).containsEntry(REF, OLD).doesNotContainKey(STAGE);
    }

    @Test
    void whatReceivePackDidNotWriteIsNeitherJudgedNorPassedOn() throws Exception {
        // receive-pack refused it: the staging ref still stands where it was set.
        git.refs.put(REF, OLD);

        final GatePush.Answer answer =
                push((old, commit) -> "never asked", upstream("never asked"))
                        .push(receivePack(), body(command(REF)), commands(command(REF)), ok());

        assertThat(answer).isInstanceOf(GatePush.Landed.class);
        assertThat(heard).as("judged, passed on and told of nothing").isEmpty();
        assertThat(git.refs).containsEntry(REF, OLD).doesNotContainKey(STAGE);
    }

    @Test
    void theRescueBesideTheTasksRefIsNeitherJudgedPassedOnNorTold() throws Exception {
        git.receives.put(RESCUE, NEW);

        final GatePush.Answer answer =
                push(
                                (old, commit) -> {
                                    heard.add("judged");
                                    return "no";
                                },
                                upstream(null))
                        .push(
                                receivePack(),
                                body(command(RESCUE)),
                                commands(command(RESCUE)),
                                ok(RESCUE));

        assertThat(answer).isInstanceOf(GatePush.Landed.class);
        assertThat(heard).isEmpty();
        assertThat(git.refs).containsEntry(RESCUE, NEW).doesNotContainKey(REF);
    }

    @Test
    void whatReceivePackDidNotWriteIsNotToldAsTakenWhereItSentNoReport() throws Exception {
        // Harm: a push that asked for no report and was refused was recorded as taken, unjudged.
        git.refs.put(REF, OLD);

        push((old, commit) -> null, null)
                .push(receivePack(), body(command(REF)), commands(command(REF)), response -> null);

        assertThat(heard).isEmpty();
        assertThat(git.refs).containsEntry(REF, OLD);
    }

    @Test
    void aRefReceivePackDidNotReportOkIsNotToldAsTaken() throws Exception {
        git.receives.put(REF, NEW);

        push(null, null).push(receivePack(), body(command(REF)), commands(command(REF)), ok());

        assertThat(heard).isEmpty();
    }

    @Test
    void aPushThatFindsAnotherHoldingTheGateIsBusyAndRunsNothing() throws Exception {
        final CountDownLatch held = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(1);
        final Thread other =
                Thread.ofVirtual()
                        .start(
                                () -> {
                                    pushing.lock();
                                    held.countDown();
                                    try {
                                        done.await();
                                    } catch (InterruptedException ex) {
                                        Thread.currentThread().interrupt();
                                    } finally {
                                        pushing.unlock();
                                    }
                                });
        held.await();
        try {
            final GatePush.Answer answer =
                    new GatePush(
                                    mirror,
                                    REF,
                                    git,
                                    pushing,
                                    Duration.ofMillis(50),
                                    (old, commit) -> null,
                                    null,
                                    null,
                                    null)
                            .push(
                                    receivePack(),
                                    body(command(REF)),
                                    commands(command(REF)),
                                    ok(REF));

            assertThat(answer)
                    .isEqualTo(
                            new GatePush.Busy(
                                    "another push of this task was judged or passed on for longer"
                                            + " than 0 seconds; nothing was taken - push again"));
            assertThat(git.calls).as("git never ran").isEmpty();
        } finally {
            done.countDown();
            other.join();
        }
    }

    @Test
    void aDeletionIsNeitherJudgedNorToldAndDeletesTheTasksRef() throws Exception {
        git.refs.put(REF, OLD);
        git.receives.put(STAGE, ZERO);
        final String[] delete = {OLD, ZERO, REF};

        final GatePush.Answer answer =
                push(
                                (old, commit) -> {
                                    heard.add("judged");
                                    return "no";
                                },
                                null)
                        .push(receivePack(), body(delete), commands(delete), ok(REF));

        assertThat(answer).isInstanceOf(GatePush.Landed.class);
        assertThat(heard).as("judged and told of nothing").isEmpty();
        assertThat(git.refs).doesNotContainKey(REF).doesNotContainKey(STAGE);
    }

    @Test
    void aGateThatNeitherJudgesNorPassesOnTakesACommitAndTellsTheListener() throws Exception {
        git.receives.put(REF, NEW);

        final GatePush.Answer answer =
                push(null, null)
                        .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));

        assertThat(answer).isInstanceOf(GatePush.Landed.class);
        assertThat(git.refs).containsEntry(REF, NEW);
        assertThat(heard).containsExactly("taken " + NEW);
    }

    @Test
    void anythingButACommitIsRefusedAndTheTasksRefStandsAsBeforeWhereNothingJudges()
            throws Exception {
        // Harm: a tag under the task's ref is never cleared, so its work can neither land nor go.
        for (final String type : List.of("tag", "tree", "blob")) {
            git.refs.put(REF, OLD);
            git.receives.put(REF, NEW);
            git.types.put(NEW, type);

            final GatePush.Answer answer =
                    push(null, null)
                            .push(
                                    receivePack(),
                                    body(command(REF)),
                                    commands(command(REF)),
                                    ok(REF));

            assertThat(answer)
                    .isEqualTo(
                            new GatePush.Refused("the push brings a " + type + ", not a commit"));
            assertThat(git.refs).as("after a %s", type).containsExactly(Map.entry(REF, OLD));
        }
        assertThat(heard).as("told of nothing").isEmpty();
    }

    @Test
    void anythingButACommitIsRefusedBeforeAJudgeThatWouldAcceptItOrAnUpstreamIsAsked()
            throws Exception {
        git.refs.put(REF, OLD);
        git.receives.put(STAGE, NEW);
        git.types.put(NEW, "tag");

        final GatePush.Answer answer =
                push(
                                (old, commit) -> {
                                    heard.add("judged");
                                    return null;
                                },
                                upstream(null))
                        .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));

        assertThat(answer).isEqualTo(new GatePush.Refused("the push brings a tag, not a commit"));
        assertThat(heard).as("judged, passed on and told of nothing").isEmpty();
        assertThat(git.refs).containsExactly(Map.entry(REF, OLD));
    }

    @Test
    void anythingButACommitIsRefusedOnTheRescueWhichStandsAsBefore() throws Exception {
        for (final String type : List.of("tag", "tree", "blob")) {
            for (final String before : List.of(ZERO, OLD)) {
                git.refs.clear();
                if (!ZERO.equals(before)) {
                    git.refs.put(RESCUE, before);
                }
                final Map<String, String> held = Map.copyOf(git.refs);
                git.receives.put(RESCUE, NEW);
                git.types.put(NEW, type);
                final String[] rescue = {before, NEW, RESCUE};

                final GatePush.Answer answer =
                        push((old, commit) -> null, null)
                                .push(receivePack(), body(rescue), commands(rescue), ok(RESCUE));

                assertThat(answer)
                        .isEqualTo(
                                new GatePush.Refused(
                                        "the push brings a " + type + ", not a commit"));
                assertThat(git.refs).as("a %s over %s", type, before).isEqualTo(held);
            }
        }
    }

    @Test
    void aPushThatBringsACommitBesideATagLeavesNeither() throws Exception {
        // Harm: the ref that was not put back held a second tag, or work said to be refused.
        final String tag = "3".repeat(40);
        final String[] rescue = {ZERO, tag, RESCUE};
        git.types.put(tag, "tag");
        for (final String own : List.of("commit", "tag")) {
            git.refs.clear();
            git.refs.put(REF, OLD);
            git.receives.put(REF, NEW);
            git.receives.put(RESCUE, tag);
            git.types.put(NEW, own);

            final GatePush.Answer answer =
                    push(null, null)
                            .push(
                                    receivePack(),
                                    body(command(REF), rescue),
                                    commands(command(REF), rescue),
                                    ok(REF, RESCUE));

            assertThat(answer)
                    .isEqualTo(new GatePush.Refused("the push brings a tag, not a commit"));
            assertThat(git.refs)
                    .as("a %s beside the tag", own)
                    .containsExactly(Map.entry(REF, OLD));
        }
        assertThat(heard).as("told of nothing").isEmpty();
    }

    @Test
    void aDeletionOfARefThatWasNotThereNeverPutsATagThere() throws Exception {
        // Harm: the refusal itself wrote the tag, from the old id only the client named.
        git.types.put(NEW, "tag");
        for (final List<String> refs : List.of(List.of(REF, RESCUE), List.of(RESCUE, REF))) {
            git.receives.put(refs.getFirst(), NEW);
            final String[] create = {ZERO, NEW, refs.getFirst()};
            final String[] delete = {NEW, ZERO, refs.getLast()};

            final GatePush.Answer answer =
                    push(null, null)
                            .push(
                                    receivePack(),
                                    body(create, delete),
                                    commands(create, delete),
                                    ok(REF, RESCUE));

            assertThat(answer)
                    .isEqualTo(new GatePush.Refused("the push brings a tag, not a commit"));
            assertThat(git.refs).as("a tag pushed to %s", refs.getFirst()).isEmpty();
        }
    }

    @Test
    void aRefusalLeavesRescuedWorkThePushNamedButNeverWrote() throws Exception {
        // Harm: receive-pack refused the stale command, and the put-back deleted the rescue.
        final String rescued = "3".repeat(40);
        final String[] stale = {ZERO, rescued, RESCUE};
        git.refs.put(REF, OLD);
        git.refs.put(RESCUE, rescued);
        git.receives.put(REF, NEW);
        git.types.put(NEW, "tag");

        final GatePush.Answer answer =
                push(null, null)
                        .push(
                                receivePack(),
                                body(command(REF), stale),
                                commands(command(REF), stale),
                                ok(REF));

        assertThat(answer).isInstanceOf(GatePush.Refused.class);
        assertThat(git.refs).containsExactlyInAnyOrderEntriesOf(Map.of(REF, OLD, RESCUE, rescued));
    }

    @Test
    void aRefNamedTwiceGoesBackToWhatItHeldBeforeThePush() throws Exception {
        // receive-pack may carry out both, one after the other.
        final String tag = "3".repeat(40);
        final String[] create = {ZERO, NEW, RESCUE};
        final String[] move = {NEW, tag, RESCUE};
        git.receives.put(RESCUE, tag);
        git.types.put(tag, "tag");

        final GatePush.Answer answer =
                push(null, null)
                        .push(
                                receivePack(),
                                body(create, move),
                                commands(create, move),
                                ok(RESCUE));

        assertThat(answer).isEqualTo(new GatePush.Refused("the push brings a tag, not a commit"));
        assertThat(git.refs).isEmpty();
    }

    @Test
    void aJudgedRefusalPutsBackTheRescueOfTheSamePush() throws Exception {
        // The client is told that both were refused.
        git.refs.put(REF, OLD);
        git.refs.put(RESCUE, OLD);
        git.receives.put(STAGE, NEW);
        git.receives.put(RESCUE, NEW);

        final GatePush.Answer answer =
                push((old, commit) -> "unsigned", null)
                        .push(
                                receivePack(),
                                body(command(REF), command(RESCUE)),
                                commands(command(REF), command(RESCUE)),
                                ok(REF, RESCUE));

        assertThat(answer).isEqualTo(new GatePush.Refused("unsigned"));
        assertThat(git.refs).containsExactlyInAnyOrderEntriesOf(Map.of(REF, OLD, RESCUE, OLD));
    }

    @Test
    void everyRefGoesBackWhenTheReadAfterReceivePackFails() throws Exception {
        // Harm: a tag nobody looked at stayed, since the read that would have found it failed.
        git.refs.put(REF, OLD);
        git.receives.put(REF, NEW);
        git.receives.put(RESCUE, NEW);
        final String[] rescue = {ZERO, NEW, RESCUE};
        git.broken =
                arguments ->
                        !git.received.isEmpty()
                                && (arguments.contains("show-ref")
                                        || arguments.contains("for-each-ref"));

        assertThatThrownBy(
                        () ->
                                push(null, null)
                                        .push(
                                                receivePack(),
                                                body(command(REF), rescue),
                                                commands(command(REF), rescue),
                                                ok(REF, RESCUE)))
                .isInstanceOf(IOException.class)
                .hasMessage("git broke");

        assertThat(git.refs).containsExactly(Map.entry(REF, OLD));
        assertThat(heard).as("told of nothing").isEmpty();
    }

    @Test
    void aPutBackThatFailsKeepsNoOtherRefFromGoingBackAndIsPassedOn() throws Exception {
        git.refs.put(REF, OLD);
        git.receives.put(REF, NEW);
        git.receives.put(RESCUE, NEW);
        git.types.put(NEW, "tag");
        final String[] rescue = {ZERO, NEW, RESCUE};
        git.broken = arguments -> arguments.contains("update-ref") && arguments.contains(REF);

        assertThatThrownBy(
                        () ->
                                push(null, null)
                                        .push(
                                                receivePack(),
                                                body(command(REF), rescue),
                                                commands(command(REF), rescue),
                                                ok(REF, RESCUE)))
                .isInstanceOf(IOException.class)
                .hasMessage("git broke");

        assertThat(git.refs).as("the rescue went back").doesNotContainKey(RESCUE);
    }

    @Test
    void aTypeThatCannotBeReadRefusesAndPutsTheRefBack() throws Exception {
        git.typesUnreadable = true;
        git.refs.put(RESCUE, OLD);
        git.receives.put(RESCUE, NEW);

        final GatePush.Answer answer =
                push(null, null)
                        .push(
                                receivePack(),
                                body(command(RESCUE)),
                                commands(command(RESCUE)),
                                ok(RESCUE));

        assertThat(answer)
                .isEqualTo(
                        new GatePush.Refused("commit " + NEW + " could not be judged; push again"));
        assertThat(git.refs).containsExactly(Map.entry(RESCUE, OLD));
    }

    @Test
    void anObjectGitDoesNotNameATypeOfIsRefused() throws Exception {
        git.receives.put(REF, NEW);
        git.types.put(NEW, "");
        final String[] create = {ZERO, NEW, REF};

        final GatePush.Answer answer =
                push(null, null).push(receivePack(), body(create), commands(create), ok(REF));

        assertThat(answer)
                .isEqualTo(new GatePush.Refused("the push brings a missing object, not a commit"));
        assertThat(git.refs).isEmpty();
    }

    @Test
    void aDeletionIsTakenWhereNothingJudgesAndBringsNoObjectToRead() throws Exception {
        git.refs.put(REF, OLD);
        git.receives.put(REF, ZERO);
        git.typesUnreadable = true;
        final String[] delete = {OLD, ZERO, REF};

        final GatePush.Answer answer =
                push(null, null).push(receivePack(), body(delete), commands(delete), ok(REF));

        assertThat(answer).isInstanceOf(GatePush.Landed.class);
        assertThat(git.refs).isEmpty();
        assertThat(heard).isEmpty();
    }

    @Test
    void aListenerThatThrowsNeverRefusesThePush() throws Exception {
        git.receives.put(REF, NEW);

        final GatePush.Answer answer =
                new GatePush(
                                mirror,
                                REF,
                                git,
                                pushing,
                                Duration.ofSeconds(1),
                                null,
                                null,
                                commit -> {
                                    throw new IllegalStateException("no mailbox");
                                },
                                null)
                        .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));

        assertThat(answer).isInstanceOf(GatePush.Landed.class);
    }

    @Test
    void theGateIsLeftFreeWhenGitOrTheJudgeFails() throws Exception {
        git.failing = true;
        assertThatThrownBy(
                        () ->
                                push((old, commit) -> null, null)
                                        .push(
                                                receivePack(),
                                                body(command(REF)),
                                                commands(command(REF)),
                                                ok(REF)))
                .isInstanceOf(IOException.class);
        assertThat(pushing.isLocked()).isFalse();
        assertThat(git.refs).doesNotContainKey(REF).doesNotContainKey(STAGE);

        git.failing = false;
        git.receives.put(STAGE, NEW);
        assertThat(
                        push(
                                        (old, commit) -> {
                                            throw new IllegalStateException("broken");
                                        },
                                        null)
                                .push(
                                        receivePack(),
                                        body(command(REF)),
                                        commands(command(REF)),
                                        ok(REF)))
                .isInstanceOf(GatePush.Refused.class);
        assertThat(pushing.isLocked()).isFalse();
    }

    private static final String ENDED =
            "the gate's git was ended while it worked on this push: its own memory limit of 1g was"
                    + " reached; nothing was taken";

    /** Has a git killed as the kernel does for memory, the first that is asked for this. */
    private void endedFor(final java.util.function.Predicate<List<String>> which) {
        ended(3);
        git.killed =
                arguments -> {
                    if (which.test(arguments)) {
                        ended(4);
                        return true;
                    }
                    return false;
                };
    }

    private GatePush.Answer pushed(
            final GitHttpServer.@Nullable Arrivals judge, final @Nullable String upstreamSays)
            throws IOException {
        final GitHttpServer.Upstream upstream =
                new GitHttpServer.Upstream() {
                    @Override
                    public void refresh() {}

                    @Override
                    public @Nullable String passOn(final String ref, final String commit) {
                        if (upstreamSays != null) {
                            ended(4);
                        }
                        return upstreamSays;
                    }
                };
        return push(judge, upstream)
                .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "unpack unpack-objects abnormal exit",
                "unpack ok\nng " + STAGE + " missing necessary objects"
            })
    void aPushWhoseGitWasEndedForMemorySaysSo(final String answer) throws Exception {
        // Harm: the agent reads a bare failure and sends the same push again and again.
        git.refs.put(REF, OLD);
        git.answer = answer;
        endedFor(arguments -> arguments.contains("receive-pack"));

        assertThat(pushed((old, commit) -> null, null)).isEqualTo(new GatePush.Refused(ENDED));
        assertThat(git.refs).containsEntry(REF, OLD).doesNotContainKey(STAGE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"update-ref", "cat-file"})
    void aGitEndedForMemoryAfterThePushWasTakenInSaysSo(final String command) throws Exception {
        // Harm: "the ref moved - push again" and "a missing object" have the agent push again.
        git.refs.put(REF, OLD);
        git.receives.put(STAGE, NEW);
        endedFor(
                arguments ->
                        arguments.contains(command)
                                && (arguments.contains(REF) || arguments.contains(NEW)));

        assertThat(pushed((old, commit) -> null, null)).isEqualTo(new GatePush.Refused(ENDED));
        assertThat(git.refs).containsEntry(REF, OLD).doesNotContainKey(STAGE);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aPushWhoseGitFailedOtherwiseNamesNoMemory(final boolean killed) throws Exception {
        // Harm: the agent makes its push smaller where something else is wrong with it.
        ended(3);
        git.refs.put(REF, OLD);
        git.answer = "unpack index-pack abnormal exit";
        git.killed =
                arguments -> {
                    if (!arguments.contains("receive-pack")) {
                        return false;
                    }
                    if (!killed) {
                        // A fetch beside it.
                        ended(4);
                    }
                    return killed;
                };

        assertThat(pushed((old, commit) -> null, null))
                .as("git's own answer goes to the agent")
                .isInstanceOf(GatePush.Landed.class);
    }

    @Test
    void aPushThatWasCarriedOutIsTakenWhateverWasEnded() throws Exception {
        // Harm: a good push is refused for a program it did not need.
        git.refs.put(REF, OLD);
        git.receives.put(STAGE, NEW);
        endedFor(arguments -> arguments.contains("receive-pack"));

        assertThat(
                        pushed(
                                (old, commit) -> {
                                    ended(5);
                                    return null;
                                },
                                null))
                .isInstanceOf(GatePush.Landed.class);
        assertThat(git.refs).containsEntry(REF, NEW);
    }

    @Test
    void aJudgesAndAnUpstreamsGitEndedForMemorySaySo() throws Exception {
        // Harm: "could not be judged; push again" has the agent do just that.
        ended(3);
        git.refs.put(REF, OLD);
        git.receives.put(STAGE, NEW);
        assertThat(
                        pushed(
                                (old, commit) -> {
                                    ended(4);
                                    throw new GitSubprocess.Failed(
                                            "git log exited 137", false, "", 137);
                                },
                                null))
                .isEqualTo(new GatePush.Refused(ENDED));

        ended(3);
        git.receives.put(STAGE, NEW);
        assertThat(
                        pushed(
                                (old, commit) -> null,
                                "the push to the upstream failed: git exited with code 137"))
                .isEqualTo(new GatePush.Refused(ENDED));
        assertThat(git.refs).containsEntry(REF, OLD).doesNotContainKey(STAGE);
    }

    @Test
    void aReasonTheForgeOrTheJudgeGaveIsKeptWhileAFetchIsEndedForMemory() throws Exception {
        // Harm: the agent never learns that the forge's policy is what it has to meet.
        final String policy = "the forge refused it: remote: error: hook died of signal 9";
        ended(3);
        git.refs.put(REF, OLD);
        git.receives.put(STAGE, NEW);
        assertThat(pushed((old, commit) -> null, policy)).isEqualTo(new GatePush.Refused(policy));

        ended(3);
        git.receives.put(STAGE, NEW);
        assertThat(
                        pushed(
                                (old, commit) -> {
                                    ended(4);
                                    return "it is not signed";
                                },
                                null))
                .isEqualTo(new GatePush.Refused("it is not signed"));

        ended(3);
        git.receives.put(STAGE, NEW);
        assertThat(
                        pushed(
                                (old, commit) -> {
                                    ended(4);
                                    throw new IOException("git log exited 128");
                                },
                                null))
                .isEqualTo(
                        new GatePush.Refused("commit " + NEW + " could not be judged; push again"));
    }

    @Test
    void anInterruptedWaitThrowsAndKeepsTheInterrupt() throws Exception {
        final Path body = body(command(REF));
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(
                            () ->
                                    push(null, null)
                                            .push(
                                                    receivePack(),
                                                    body,
                                                    commands(command(REF)),
                                                    ok(REF)))
                    .isInstanceOf(IOException.class)
                    .hasMessage("interrupted while waiting for another push");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        assertThat(git.calls).isEmpty();
    }

    private GatePush push(
            final GitHttpServer.@Nullable Arrivals judge,
            final GitHttpServer.@Nullable Upstream upstream) {
        return new GatePush(
                mirror,
                REF,
                git,
                pushing,
                Duration.ofSeconds(1),
                judge,
                upstream,
                commit -> heard.add("taken " + commit),
                new OwnMemory(new MemoryGroup(dir.resolve("gate")), new PersonMemory(dir)));
    }

    /**
     * Says how often the kernel ended a process of this gate, each time at the gate's own limit.
     */
    private void ended(final int times) {
        try {
            final Path group = Files.createDirectories(dir.resolve("gate"));
            Files.writeString(group.resolve("memory.max"), "1073741824\n");
            Files.writeString(group.resolve("memory.events"), "oom_kill " + times + "\n");
            Files.writeString(group.resolve("memory.events.local"), "oom " + times + "\n");
            Files.writeString(dir.resolve("memory.events.local"), "oom 0\n");
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private List<String> receivePack() {
        return List.of("--git-dir", mirror.toString(), "receive-pack", "--stateless-rpc");
    }

    private String tip(final String ref) {
        return git.refs.getOrDefault(ref, ZERO);
    }

    private GitHttpServer.Upstream upstream(final @Nullable String said) {
        return new GitHttpServer.Upstream() {
            @Override
            public void refresh() {}

            @Override
            public @Nullable String passOn(final String ref, final String commit) {
                heard.add("passed " + ref + " " + commit);
                return said;
            }
        };
    }

    private static String[] command(final String ref) {
        return new String[] {OLD, NEW, ref};
    }

    private static List<String[]> commands(final String[]... commands) {
        return List.of(commands);
    }

    /** Writes a request whose commands are these, as a client sends them, and a pack after. */
    private Path body(final String[]... commands) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean first = true;
        for (final String[] command : commands) {
            out.writeBytes(
                    PktLine.packetLine(
                            String.join(" ", command)
                                    + (first ? "\0report-status side-band-64k" : "")
                                    + "\n"));
            first = false;
        }
        out.writeBytes("0000PACK".getBytes(StandardCharsets.US_ASCII));
        final Path body = Files.createTempFile(dir, "request-", ".git");
        Files.write(body, out.toByteArray());
        return body;
    }

    private static java.util.function.Function<byte[], @Nullable Set<String>> ok(
            final String... refs) {
        return response -> Set.of(refs);
    }

    /**
     * Keeps refs as git does: show-ref and for-each-ref read them, update-ref sets and deletes them
     * under its compare, receive-pack writes what a test said it would, and every object is a
     * commit unless a test says otherwise.
     */
    private static final class FakeGit implements GitHttpServer.GitProcess {

        private final Map<String, String> refs = new HashMap<>();
        private final Map<String, String> receives = new HashMap<>();
        private final Map<String, String> appearing = new HashMap<>();
        private final Map<String, String> types = new HashMap<>();
        private final List<List<String>> calls = new ArrayList<>();
        private List<String> received = List.of();
        private @Nullable String stagedAtReceive;
        private String answer = "report";
        private boolean failing;
        private boolean typesUnreadable;
        private java.util.function.Predicate<List<String>> broken = arguments -> false;
        private java.util.function.Predicate<List<String>> killed = arguments -> false;

        @Override
        public boolean streamKilled(
                final List<String> arguments, final Path input, final OutputStream output)
                throws IOException {
            stream(arguments, input, output);
            return killed.test(arguments);
        }

        @Override
        public byte[] run(final List<String> arguments, final byte[] input) throws IOException {
            return run(arguments, false);
        }

        @Override
        public byte[] runOrFail(final List<String> arguments, final byte[] input)
                throws IOException {
            return run(arguments, true);
        }

        private byte[] run(final List<String> arguments, final boolean mustSucceed)
                throws IOException {
            calls.add(arguments);
            if (broken.test(arguments)) {
                throw new IOException("git broke");
            }
            if (killed.test(arguments)) {
                throw new GitSubprocess.Failed("git exited 137", false, "", 137);
            }
            if (arguments.contains("show-ref") || arguments.contains("for-each-ref")) {
                final String ref = arguments.getLast();
                final String held = refs.get(ref);
                return (held == null
                                ? ""
                                : arguments.contains("--format=%(objectname) %(refname)")
                                        ? held + " " + ref + "\n"
                                        : held + "\n")
                        .getBytes(StandardCharsets.US_ASCII);
            }
            if (arguments.contains("cat-file")) {
                if (typesUnreadable) {
                    throw new IOException("git cat-file timed out");
                }
                return types.getOrDefault(arguments.getLast(), "commit")
                        .getBytes(StandardCharsets.US_ASCII);
            }
            final int at = arguments.indexOf("update-ref");
            if (at >= 0) {
                try {
                    update(arguments.subList(at + 1, arguments.size()));
                } catch (IOException ex) {
                    // As with git: its exit is seen only by who asks for it.
                    if (mustSucceed) {
                        throw ex;
                    }
                }
            }
            return new byte[0];
        }

        /** {@code [-d] <ref> [<new>] [<old>]}, as update-ref takes them. */
        private void update(final List<String> arguments) throws IOException {
            final boolean delete = "-d".equals(arguments.getFirst());
            final String ref = arguments.get(delete ? 1 : 0);
            refs.putAll(appearing);
            appearing.clear();
            if (arguments.size() > 2) {
                final String expected = arguments.get(2);
                final String now = refs.getOrDefault(ref, ZERO);
                if (!expected.equals(now)) {
                    throw new IOException("cannot lock ref '" + ref + "'");
                }
            }
            if (delete) {
                refs.remove(ref);
            } else {
                refs.put(ref, arguments.get(1));
            }
        }

        @Override
        public void stream(
                final List<String> arguments, final Path input, final OutputStream output)
                throws IOException {
            calls.add(arguments);
            if (failing) {
                throw new IOException("receive-pack died");
            }
            received = arguments;
            stagedAtReceive = refs.get(STAGE);
            receives.forEach(
                    (ref, commit) -> {
                        if (ZERO.equals(commit)) {
                            refs.remove(ref);
                        } else {
                            refs.put(ref, commit);
                        }
                    });
            receives.clear();
            output.write(answer.getBytes(StandardCharsets.UTF_8));
        }
    }
}
