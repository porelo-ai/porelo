package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.FixtureAgent;
import org.fuin.porelo.app.MemoryCounts;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.AgentEnding;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.taskstate.AgentBinary;
import org.fuin.porelo.app.taskstate.MemoryEnding;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.contracts.daemon.taskcontrol.TaskEndedBy;
import org.fuin.porelo.runtime.PinnedBinary;
import org.fuin.porelo.runtime.container.AgentExit;
import org.fuin.porelo.runtime.container.CommandOutcome;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Sidecar;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * A task whose agent memory ended says so in its row, for a run, a run nothing waited on any more
 * and a session alike. Harm where it does not: the person sees a task whose agent is gone and
 * starts it again into the same limit.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class MemoryEndToldTest {

    private static final String TASK = StartRunPinTest.CONTAINER;

    private static final String ID = "c0ffee".repeat(10) + "abcd";

    private static final String REACHED = "its memory limit of 256m was reached";

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final RecordingRuntime runtime = new RecordingRuntime();

    private final RecordingRuntime.Task task = new RecordingRuntime.Task(TASK, ID);

    private final StringWriter said = new StringWriter();

    private PoreloContext context;

    private MemoryCounts counts;

    @BeforeEach
    void aRunningTask() throws IOException {
        context = StartRunPinTest.context(runner, dir).withRuntimes(settings -> runtime);
        TaskIdentityFixture.running(context.paths(), TASK, "acme", "t1", ID);
        task.running = true;
        task.labels.put(Sidecar.PROJECT_LABEL, "acme");
        task.labels.put(Sidecar.CLASS_LABEL, "guarded");
        task.labels.put(Sidecar.TASK_LABEL, "t1");
        task.answers.put("sh", new RecordingRuntime.Reply(0, "0 0"));
        runtime.state().tasks.put(TASK, task);
        counts = new MemoryCounts(context, task.pid);
    }

    private Path state() {
        return context.paths().tasks().containerState(TASK);
    }

    private void mode(final TaskMode mode) throws IOException {
        new TaskProfile(
                        TaskProfile.VERSION,
                        FixtureAgent.name(),
                        mode,
                        mode == TaskMode.UNATTENDED ? "echo marker" : null,
                        null,
                        "2026-11-14T09:00:00Z",
                        "deny")
                .writeTo(state());
    }

    /** The row a new reader answers, as after a restart of the daemon. */
    private Map<String, Object> row() {
        return new TaskInventory(
                        TaskInventory.Parts.of(context),
                        null,
                        new AgentEnding(AgentEnding.Parts.of(context)))
                .tasks()
                .getFirst()
                .asMap();
    }

    private void saysTheLimit(final Map<String, Object> row) {
        assertThat(row)
                .as("said: %s", said)
                .containsEntry("endedBy", TaskEndedBy.MEMORY_LIMIT)
                .containsEntry("activity", "ENDED");
        assertThat((Map<?, ?>) row.get("agentEnded"))
                .extracting("finished", "source", "error", "limit")
                .containsExactly(false, "porelo", REACHED, false);
    }

    /** Its agent answers one code, once it did what the test says. */
    private final class Ending extends TaskRunner {

        private final CommandOutcome outcome;

        private final int code;

        Ending(final CommandOutcome outcome, final int code) {
            super(runner, context.paths(), runtime);
            this.outcome = outcome;
            this.code = code;
        }

        @Override
        public AgentBinary.Checked agentBinary(
                final String container,
                final org.fuin.porelo.agent.api.AgentDefinition definition) {
            return new AgentBinary.Pinned(
                    "preview",
                    new PinnedBinary.Pinned("preview", List.of("/usr/local/bin/preview")));
        }

        @Override
        public CommandOutcome runAgent(
                final InstalledAgent agent,
                final AgentBinary.Pinned binary,
                final String container,
                final org.fuin.porelo.agent.api.RunRequest request,
                final @org.jspecify.annotations.Nullable String effort,
                final Map<String, String> environment,
                final Path logFile,
                final Duration timeout,
                final org.fuin.porelo.runtime.container.@org.jspecify.annotations.Nullable RunClient
                        client) {
            try {
                counts.task(1, 1);
                Files.writeString(
                        java.util.Objects.requireNonNull(client, "client").exit(), code + "\n");
            } catch (IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
            return outcome;
        }
    }

    private void run(final int code) throws IOException {
        run(new CommandOutcome.Ended(code), code);
    }

    private void run(final CommandOutcome outcome, final int code) throws IOException {
        final Path file = StartRunPinTest.projectFile(dir, StartRunPinTest.MINIMAL);
        final TaskLaunch launch =
                new TaskLaunch(
                        context, StartRunPinTest.request(file).prompt("echo marker").build());
        try (InstalledAgents agents = context.agents()) {
            final StartResult ran =
                    launch.runAgent(
                            new Ending(outcome, code),
                            agents.find(FixtureAgent.name()).orElseThrow(),
                            TASK,
                            Map.of(),
                            new PrintedNotices(
                                    new PrintWriter(said, true), new PrintWriter(said, true)));
            assertThat(ran).as("said: %s", said).isEqualTo(new StartResult.Started(code));
        }
    }

    @Test
    void aRunEndedAtItsTasksLimitSaysSoUntilTheNextRunBegins() throws IOException {
        StartRunPinTest.installStub(context);
        mode(TaskMode.UNATTENDED);

        run(137);

        saysTheLimit(row());

        counts.task(0, 0);
        run(3);

        assertThat(row()).as("an old reason for a new end").doesNotContainKey("endedBy");
    }

    // Harm: a task ended whole for memory reads as one a person stopped.
    @Test
    void aRunWhoseWholeTaskEndedAtItsLimitSaysSoWhateverItsClientAnswered() throws IOException {
        StartRunPinTest.installStub(context);
        mode(TaskMode.UNATTENDED);

        run(new CommandOutcome.TaskGone(255), 255);

        saysTheLimit(row());
    }

    @Test
    void aRunNothingWaitedOnAnyMoreSaysTheSameOnceItIsSettled() throws IOException {
        StartRunPinTest.installStub(context);
        mode(TaskMode.UNATTENDED);
        runner.answering("systemctl is-system-running", "running\n");
        final RunLimit.Run run = new RunLimit.Run("aaaa", MachineBoot.current(), true);
        RunLimit.started(state(), 30, Instant.now(), new RunLimit.Waiter(4242, 1L), run);
        MemoryEnding.of(context).begins(TASK, run.id());
        counts.task(1, 1);
        Files.writeString(RunLimit.exitFile(state(), run.id()), "137\n");
        new TaskRunRecords(context)
                .started(TASK, "acme", null, Map.of(), FixtureAgent.name(), null, "default");
        final RunSettling settling =
                new RunSettling(
                        context,
                        said::append,
                        Instant::now,
                        waiter -> false,
                        MachineBoot::current,
                        AgentEnding.of(context));

        assertThat(settling.settle(TASK, true)).as("said: %s", said).isTrue();

        saysTheLimit(row());
        assertThat(
                        (Map<?, ?>)
                                new TaskRunRecords(context)
                                        .since("acme", Instant.EPOCH)
                                        .getFirst()
                                        .get("agentEnded"))
                .as("the record kept of the run says it too")
                .extracting("error")
                .isEqualTo(REACHED);
    }

    @Test
    void aSessionsAgentEndedAtItsTasksLimitSaysBothAndASecondEndIsAnother() throws IOException {
        mode(TaskMode.AGENT);
        MemoryEnding.of(context).begins(TASK, null);
        assertThat(row()).as("while it goes on").doesNotContainKeys("endedBy", "agentEnded");
        counts.task(1, 1);
        task.exit = new AgentExit(137, null);

        final Map<String, Object> first = row();

        saysTheLimit(first);
        assertThat(row().get("agentEnded")).as("the same end").isEqualTo(first.get("agentEnded"));

        MemoryEnding.of(context).begins(TASK, null);
        counts.task(2, 2);
        final Map<String, Object> second = row();

        saysTheLimit(second);
        assertThat(((Map<?, ?>) second.get("agentEnded")).get("at"))
                .as("a mark a person set on the first end does not hide this one")
                .isNotEqualTo(((Map<?, ?>) first.get("agentEnded")).get("at"));
    }

    @Test
    void aSessionsEndIsReadBeforeAStopTakesTheCountsAway() throws IOException {
        mode(TaskMode.AGENT);
        MemoryEnding.of(context).begins(TASK, null);
        counts.task(1, 1);
        task.exit = new AgentExit(137, null);

        new TaskControl(context).stop(TASK);

        assertThat(MemoryEnding.endedBy(state()))
                .as("nothing listed the task between its end and its stop")
                .isNotNull();
    }

    @Test
    void aTaskNobodyListsIsLookedAtByTheDaemonsPass() throws IOException {
        // Harm: a build ended hours before is said to have ended the agent.
        mode(TaskMode.UNATTENDED);
        MemoryEnding.of(context).begins(TASK, "aaaa");
        counts.task(1, 1);

        new RunLimitWatch(context, Duration.ofMinutes(1), said::append).passOnce();

        assertThat(state().resolve("memory-seen.json"))
                .as("said: %s", said)
                .content()
                .contains("\"ended\":1");
    }

    /** Takes the task away for one pass and returns how often its session was asked in all. */
    private long askedAfterAPassWithoutTheTask(final Runnable look, final Runnable pass)
            throws IOException {
        // Memory ended a process of it, and its agent goes on: only the pause keeps a question off.
        mode(TaskMode.UNATTENDED);
        MemoryEnding.of(context).begins(TASK, null);
        counts.task(1, 1);
        look.run();
        final Path away = dir.resolve("away");
        Files.move(state(), away);
        runtime.state().tasks.remove(TASK);

        pass.run();

        Files.move(away, state());
        runtime.state().tasks.put(TASK, task);
        look.run();
        return runtime.state().asked.stream().filter(("agentExit " + TASK)::equals).count();
    }

    /** Harm: the daemon grows with each removed task a process of which memory had ended. */
    @Test
    void aPassThatFindsNoTaskForgetsWhatWasAskedOfTheLastOne() throws IOException {
        final RunLimitWatch watch = new RunLimitWatch(context, Duration.ofMinutes(1), said::append);

        assertThat(askedAfterAPassWithoutTheTask(watch::passOnce, watch::passOnce))
                .as("said: %s", said)
                .isEqualTo(2);
    }

    /** Harm: the same, in the listing the daemon's clients and its journal share. */
    @Test
    void theJournalsLookForgetsWhatAListingAskedOfATaskThatIsGone() throws IOException {
        final TaskInventory inventory =
                new TaskInventory(
                        TaskInventory.Parts.of(context),
                        null,
                        new AgentEnding(AgentEnding.Parts.of(context)));
        final ActivityWatch watch = new ActivityWatch(ActivityWatch.Parts.of(context, inventory));

        assertThat(askedAfterAPassWithoutTheTask(inventory::tasks, watch::look)).isEqualTo(2);
    }

    @Test
    void anAgentThatFinishedIsNotSaidToHaveBeenEnded() throws IOException {
        mode(TaskMode.UNATTENDED);
        MemoryEnding.of(context).begins(TASK, "aaaa");
        counts.task(1, 1);
        MemoryEnding.of(context).runEnded(TASK, "aaaa", 137, null);
        Files.writeString(state().resolve("task.log"), "finished\n");
        final AgentEnding.Ended ended =
                new AgentEnding(
                                runtime,
                                java.time.Clock.systemUTC(),
                                (agent, lines) ->
                                        new org.fuin.porelo.agent.api.AgentEnd(
                                                true, "", "agent", null))
                        .about(TASK, true, FixtureAgent.name(), state());

        assertThat(ended).isNotNull();
        assertThat(ended.finished()).isTrue();
        assertThat(ended.endedBy()).isNull();
    }
}
