package org.fuin.porelo.app.taskstate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.fuin.porelo.app.MemoryCounts;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.daemon.taskcontrol.TaskEndedBy;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.container.AgentExit;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tells which memory bound ended a task's agent from the kernel's counts. Harm where it is wrong: a
 * person raises the wrong limit, or looks for memory where something else ended the task.
 */
class MemoryEndingTest {

    private static final String TASK = "porelo-uc-all";

    private static final Instant START = Instant.parse("2026-11-14T09:00:00Z");

    @TempDir Path dir;

    private final RecordingRuntime runtime = new RecordingRuntime();

    private final RecordingRuntime.Task task =
            new RecordingRuntime.Task(TASK, "c0ffee".repeat(10) + "abcd");

    private Instant now = START;

    private MemoryCounts counts;

    private MemoryEnding memory;

    private Path state;

    @BeforeEach
    void aRunningTaskWithNothingReached() throws IOException {
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        new XdgPaths(
                                                dir.resolve("config"),
                                                dir.resolve("data"),
                                                dir.resolve("state"),
                                                dir.resolve("run"),
                                                dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(settings -> runtime);
        task.running = true;
        runtime.state().tasks.put(TASK, task);
        counts = new MemoryCounts(context, task.pid);
        state = Files.createDirectories(context.paths().tasks().containerState(TASK));
        final MemoryEnding.Parts parts = MemoryEnding.Parts.of(context);
        memory =
                new MemoryEnding(
                        new MemoryEnding.Parts(
                                parts.containers(),
                                parts.processes(),
                                parts.sessions(),
                                parts.state(),
                                parts.machine(),
                                parts.person(),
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
                                }));
    }

    private @Nullable String word() {
        final MemoryEnding.Ended ended = MemoryEnding.endedBy(state);
        return ended == null ? null : ended.by().word();
    }

    private void killed() throws IOException {
        memory.runEnded(TASK, "aaaa", 137, null);
    }

    @Test
    void theTasksOwnLimitIsNamedWithItsSize() throws IOException {
        counts.task(3, 3);
        memory.begins(TASK, "aaaa");
        counts.task(4, 4);

        killed();

        assertThat(word()).isEqualTo(TaskEndedBy.MEMORY_LIMIT);
        assertThat(MemoryEnding.endedBy(state).error())
                .isEqualTo("its memory limit of 256m was reached");
    }

    @Test
    void thePersonsBoundIsNamedWhenItAndNotTheTasksWasReached() throws IOException {
        memory.begins(TASK, "aaaa");
        counts.task(0, 1);
        counts.person(1);

        killed();

        assertThat(word()).isEqualTo(TaskEndedBy.PERSON_MEMORY_LIMIT);
        assertThat(MemoryEnding.endedBy(state).error())
                .isEqualTo("the memory limit of this account on the host was reached");
    }

    @Test
    void theMachineIsNamedWhenNoBoundOfTheTaskOrThePersonWasReached() throws IOException {
        memory.begins(TASK, "aaaa");
        counts.task(0, 1);

        killed();

        assertThat(word()).isEqualTo(TaskEndedBy.MACHINE_MEMORY);
        assertThat(MemoryEnding.endedBy(state).error()).isEqualTo("the machine had no memory left");
    }

    @Test
    void anotherTasksReachingOfThePersonsBoundExplainsNothing() throws IOException {
        memory.begins(TASK, "aaaa");
        counts.person(1);

        killed();

        assertThat(word()).as("no process of this task was ended for memory").isNull();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 143})
    void anAgentThatEndedOtherwiseNamesNoMemoryThoughAChildOfItWasEnded(final int code)
            throws IOException {
        memory.begins(TASK, "aaaa");
        counts.task(1, 1);

        memory.runEnded(TASK, "aaaa", code, null);

        assertThat(word()).isNull();
    }

    @ParameterizedTest
    @ValueSource(ints = {70, 128, 137, 143})
    void aRunWhoseWholeTaskEndedIsNamedWhateverItsClientSaid(final int code) throws IOException {
        // A gVisor task ends whole, and what waited on its agent never learns how the agent ended.
        counts.bySlice("ab".repeat(32));
        memory.begins(TASK, "aaaa");
        counts.task(2, 1);

        memory.runEnded(TASK, "aaaa", code, null);

        assertThat(word()).isEqualTo(TaskEndedBy.MEMORY_LIMIT);
    }

    @ParameterizedTest
    @CsvSource({"0, 1", "128, 0"})
    void aRunOfAWholeTaskNamesNoMemoryWhereItEndedWellOrNothingWasEnded(
            final int code, final int ended) throws IOException {
        counts.bySlice("ab".repeat(32));
        memory.begins(TASK, "aaaa");
        counts.task(1, ended);

        memory.runEnded(TASK, "aaaa", code, null);

        assertThat(word()).isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aWholeTaskEndedForMemoryIsNamedThoughALookSawTheKillBeforeItWasGone(final boolean attended)
            throws IOException {
        counts.bySlice("ab".repeat(32));
        memory.begins(TASK, attended ? null : "aaaa");
        now = START.plusSeconds(60);
        counts.task(2, 1);
        memory.look(TASK);
        now = START.plusSeconds(63);
        stopped(true);

        if (attended) {
            memory.look(TASK);
        } else {
            memory.taskGone(TASK, "aaaa", null);
        }

        assertThat(word()).isEqualTo(TaskEndedBy.MEMORY_LIMIT);
    }

    @Test
    void aStoppedSessionWhoseBoundCannotBeToldIsNotAskedForAgain() throws IOException {
        counts.bySlice("ab".repeat(32));
        counts.unreadablePerson();
        memory.begins(TASK, null);
        now = START.plusSeconds(60);
        counts.task(2, 1);
        memory.look(TASK);
        now = START.plusSeconds(63);
        stopped(true);

        memory.look(TASK);

        assertThat(word()).isNull();
        assertThat(state.resolve("memory-began.json")).doesNotExist();
    }

    @Test
    void aWholeTaskStoppedLongAfterAKillWasSeenNamesNoMemory() throws IOException {
        counts.bySlice("ab".repeat(32));
        memory.begins(TASK, "aaaa");
        counts.task(2, 1);
        memory.look(TASK);
        now = START.plusSeconds(60);
        stopped(true);

        memory.taskGone(TASK, "aaaa", null);

        assertThat(word()).isNull();
    }

    @Test
    void whatCannotBeReadNamesNothing() throws IOException {
        memory.begins(TASK, "aaaa");
        counts.task(0, 1);
        counts.unreadablePerson();

        killed();

        assertThat(word()).as("the person's bound or the machine: not known which").isNull();
    }

    @Test
    void aSessionThatCouldNotReadTheCountsIsNotReadAgainstThoseOfAnEarlierOne() throws IOException {
        memory.begins(TASK, null);
        counts.task(1, 1);
        runtime.state().refusing.put("markOf", "it does not answer");
        memory.begins(TASK, null);
        task.exit = new AgentExit(137, START);

        memory.look(TASK);

        assertThat(word()).isNull();
    }

    @Test
    void theNextRunForgetsTheReasonThoughItsOwnCountsCannotBeRead() throws IOException {
        memory.begins(TASK, "aaaa");
        counts.task(1, 1);
        killed();
        assertThat(word()).isNotNull();
        runtime.state().refusing.put("markOf", "it does not answer");

        memory.begins(TASK, "bbbb");

        assertThat(word()).isNull();
    }

    @Test
    void aLateEndOfAnEarlierRunIsNotTakenForTheLaterOnes() throws IOException {
        memory.begins(TASK, "bbbb");
        counts.task(1, 1);

        killed();

        assertThat(word()).isNull();
    }

    @Test
    void ofAStoppedContainerThePersonsBoundIsLookedAtBeforeTheTasksLimit() throws IOException {
        memory.begins(TASK, "aaaa");
        counts.person(1);
        stopped(true);

        killed();

        assertThat(word()).isEqualTo(TaskEndedBy.PERSON_MEMORY_LIMIT);
    }

    @Test
    void ofAStoppedContainerEndedForMemoryTheTasksLimitIsNamedOtherwise() throws IOException {
        memory.begins(TASK, "aaaa");
        stopped(true);

        killed();

        assertThat(word()).isEqualTo(TaskEndedBy.MEMORY_LIMIT);
    }

    @Test
    void aContainerAPersonStoppedNamesNoMemoryThoughThePersonsBoundWasReached() throws IOException {
        // A stop kills what does not end by itself, so its run answers 137 too.
        memory.begins(TASK, "aaaa");
        counts.person(1);
        stopped(false);

        killed();

        assertThat(word()).isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aContainerAPersonStoppedNamesNoMemoryThoughAProgramInItWasEndedForItBefore(
            final boolean attended) throws IOException {
        memory.begins(TASK, attended ? null : "aaaa");
        counts.task(1, 1);
        memory.look(TASK);
        now = START.plusSeconds(60);
        // The runtime says so of a container in which the kernel ended any program.
        stopped(true);

        if (attended) {
            memory.look(TASK);
        } else {
            killed();
        }

        assertThat(word()).isNull();
    }

    @Test
    void aStoppedContainerNamesNoMemoryForWhatWasEndedInItBeforeTheRunBegan() throws IOException {
        counts.task(1, 1);
        memory.begins(TASK, "aaaa");
        stopped(true);

        killed();

        assertThat(word()).isNull();
    }

    private void stopped(final boolean forMemory) throws IOException {
        counts.stopped();
        task.running = false;
        task.endedForMemory = forMemory;
    }

    @Test
    void aSessionsAgentThatWasKilledIsNamedAtTheMomentItEnded() throws IOException {
        memory.begins(TASK, null);
        counts.task(1, 1);
        now = START.plusSeconds(90);
        task.exit = new AgentExit(137, START.plusSeconds(60));

        memory.look(TASK);

        assertThat(word()).isEqualTo(TaskEndedBy.MEMORY_LIMIT);
        assertThat(MemoryEnding.endedBy(state).at()).isEqualTo(START.plusSeconds(60));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 10})
    void aSessionWhoseWholeTaskEndedAndLeftItsCountsIsNamed(final int seconds) throws IOException {
        // A gVisor task ends whole, so nobody is left to say how its agent ended.
        memory.begins(TASK, null);
        now = START.plusSeconds(60);
        counts.task(1, 1);
        if (seconds > 0) {
            memory.look(TASK);
            assertThat(word()).as("its last processes are still ending").isNull();
            now = now.plusSeconds(seconds);
        }
        counts.empty();

        memory.look(TASK);

        assertThat(word()).isEqualTo(TaskEndedBy.MEMORY_LIMIT);
    }

    @Test
    void aSessionWhoseWholeTaskWasStoppedNamesNoMemory() throws IOException {
        memory.begins(TASK, null);
        counts.empty();
        now = START.plusSeconds(60);

        memory.look(TASK);

        assertThat(word()).isNull();
    }

    @Test
    void aSessionsAgentThatOutlivedAChildIsAskedNoMoreUntilTheNextIsEnded() throws IOException {
        memory.begins(TASK, null);
        counts.task(1, 1);
        for (final int seconds : new int[] {0, 1, 11, 12, 30, 45}) {
            now = START.plusSeconds(seconds);
            memory.look(TASK);
        }

        assertThat(word()).isNull();
        assertThat(runtime.state().asked)
                .as("a list is read every second: the container is not asked each time")
                .filteredOn(("agentExit " + TASK)::equals)
                .hasSize(2);

        now = START.plusSeconds(60);
        counts.task(2, 2);
        task.exit = new AgentExit(137, null);
        memory.look(TASK);

        assertThat(word()).isEqualTo(TaskEndedBy.MEMORY_LIMIT);
        assertThat(MemoryEnding.endedBy(state).at()).isEqualTo(now);
    }

    /** Harm: the daemon grows with each removed task a process of which memory had ended. */
    @Test
    void whenATasksSessionWasAskedIsKeptNoLongerThanTheTask() throws IOException {
        memory.begins(TASK, null);
        counts.task(1, 1);
        memory.look(TASK);
        final Path away = state.resolveSibling("away");
        Files.move(state, away);
        memory.look("porelo-p-another");

        Files.move(away, state);
        memory.look(TASK);

        assertThat(runtime.state().asked)
                .as("asked anew within the pause between two questions")
                .filteredOn(("agentExit " + TASK)::equals)
                .hasSize(2);
    }

    /** Ends the agent by signal 9 now and has it noticed as it would be. */
    private void killedNow(final boolean attended) throws IOException {
        if (attended) {
            task.exit = new AgentExit(137, now);
            now = now.plusSeconds(10);
            memory.look(TASK);
        } else {
            killed();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aChildEndedForMemoryDoesNotExplainTheEndOfAnAgentThatWentOn(final boolean attended)
            throws IOException {
        memory.begins(TASK, attended ? null : "aaaa");
        counts.task(1, 1);
        memory.look(TASK);
        now = START.plusSeconds(60);

        killedNow(attended);

        assertThat(word()).isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anEndRightAfterARiseWasSeenIsNotLost(final boolean attended) throws IOException {
        memory.begins(TASK, attended ? null : "aaaa");
        counts.task(1, 1);
        memory.look(TASK);
        now = START.plusSeconds(9);

        killedNow(attended);

        assertThat(word()).isEqualTo(TaskEndedBy.MEMORY_LIMIT);
    }

    @Test
    void whatIsEndedInTheShellAfterAKilledAgentDoesNotExplainItsEnd() throws IOException {
        memory.begins(TASK, null);
        task.exit = new AgentExit(137, START.plusSeconds(30));
        now = START.plusSeconds(40);
        memory.look(TASK);
        now = START.plusSeconds(50);
        counts.task(1, 1);

        memory.look(TASK);

        assertThat(word()).isNull();
    }

    @Test
    void thePersonsBoundReachedLongBeforeIsNotNamedForAStoppedContainer() throws IOException {
        memory.begins(TASK, "aaaa");
        counts.person(1);
        memory.look(TASK);
        now = START.plusSeconds(60);
        stopped(true);

        killed();

        assertThat(word()).isEqualTo(TaskEndedBy.MEMORY_LIMIT);
    }

    @Test
    void aTaskAtItsLimitForHoursIsStillNamed() throws IOException {
        memory.begins(TASK, "aaaa");
        for (int rise = 1; rise <= 102; rise++) {
            now = now.plusSeconds(10);
            counts.task(rise, rise);
            memory.look(TASK);
        }
        now = now.plusSeconds(10);
        counts.task(103, 103);

        killed();

        assertThat(word()).isEqualTo(TaskEndedBy.MEMORY_LIMIT);
    }

    @Test
    void aSessionWithNothingEndedForMemoryIsNeverAsked() throws IOException {
        memory.begins(TASK, null);
        task.exit = new AgentExit(137, START);

        memory.look(TASK);

        assertThat(word()).as("a person killed it").isNull();
        assertThat(runtime.state().asked).doesNotContain("agentExit " + TASK);
    }

    @Test
    void aSessionsAgentThePersonLeftNamesNothingWhateverIsEndedInTheShellAfterIt()
            throws IOException {
        memory.begins(TASK, null);
        counts.task(1, 1);
        task.exit = new AgentExit(0, START);
        memory.look(TASK);
        now = START.plusSeconds(60);
        counts.task(2, 2);

        memory.look(TASK);

        assertThat(word()).isNull();
    }

    @ParameterizedTest
    @ValueSource(ints = {86400, -86400})
    void aMomentTheContainerCannotHaveSeenIsNotRepeated(final int seconds) throws IOException {
        memory.begins(TASK, null);
        counts.task(1, 1);
        task.exit = new AgentExit(137, START.plusSeconds(seconds));

        memory.look(TASK);

        assertThat(word()).isEqualTo(TaskEndedBy.MEMORY_LIMIT);
        assertThat(MemoryEnding.endedBy(state).at()).isEqualTo(START);
    }

    @Test
    void aRunIsNotReadAsASession() throws IOException {
        memory.begins(TASK, "aaaa");
        counts.task(1, 1);
        task.exit = new AgentExit(137, START);

        memory.look(TASK);

        assertThat(word()).as("its waiter says how it ended").isNull();
    }
}
