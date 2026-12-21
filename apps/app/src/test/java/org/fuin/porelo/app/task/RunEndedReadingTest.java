package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.fuin.porelo.app.FixtureAgent;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.recording.LackingRuntime;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins that a runtime without the process role reads as one that did not say which processes run in
 * a task: its agent may still run, so a second agent is not started beside it.
 */
class RunEndedReadingTest {

    private static final String CONTAINER = "porelo-uc-shell-1";

    @TempDir Path dir;

    private PoreloContext on(final ContainerRuntime runtime, final RecordingRuntime.State state)
            throws Exception {
        final RecordingRuntime.Task task = new RecordingRuntime.Task(CONTAINER, "a1b2c3d4e5f6");
        task.running = true;
        state.tasks.put(CONTAINER, task);
        final PoreloContext context =
                StartRunPinTest.context(new FakeCommandRunner(), dir)
                        .withRuntimes(settings -> runtime);
        StartRunPinTest.installStub(context);
        return context;
    }

    @Test
    void aTaskWithoutItsAgentsProcessHasNoAgentRunning() throws Exception {
        final RecordingRuntime runtime = new RecordingRuntime();
        final PoreloContext context = on(runtime, runtime.state());

        assertThat(
                        RunEndedReading.agentMayRunIn(
                                context, context::agents, CONTAINER, FixtureAgent.name()))
                .as("its processes were read, and none is its agent's")
                .isFalse();
    }

    @Test
    void aRuntimeWithoutTheProcessRoleLeavesTheAgentMayStillRun() throws Exception {
        final LackingRuntime runtime = LackingRuntime.withoutProcesses();
        final PoreloContext context = on(runtime, runtime.state());

        assertThat(
                        RunEndedReading.agentMayRunIn(
                                context, context::agents, CONTAINER, FixtureAgent.name()))
                .as("what cannot be read counts as running")
                .isTrue();
        assertThat(runtime.state().asked)
                .as("no process asked of a runtime that tells none")
                .noneMatch(line -> line.startsWith("processes "));
    }
}
