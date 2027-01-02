package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.app.FixtureAgent;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.AgentEnding;
import org.fuin.porelo.runtime.container.AgentExit;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.recording.LackingRuntime;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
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

    /** Harm: an agent at its prompt, started again by hand too, is taken for one that ended. */
    @Test
    void anAttendedAgentWhoseProcessIsThereHasNotEndedWhateverItsContainerSays() throws Exception {
        final RecordingRuntime runtime = new RecordingRuntime();
        final PoreloContext context = on(runtime, runtime.state());
        final RecordingRuntime.Task task = runtime.state().tasks.get(CONTAINER);
        final Instant started = Instant.now().minusSeconds(60);
        task.exit = new AgentExit(143, started.plusSeconds(30));
        final String binary;
        try (var agents = context.agents()) {
            binary = agents.find(FixtureAgent.name()).orElseThrow().definition().binary();
        }
        task.processes.add(List.of("/usr/local/bin/" + binary));

        assertThat(session(context, started)).as("its process is there").isNull();
        assertThat(runtime.state().asked).doesNotContain("agentExit " + CONTAINER);

        task.processes.clear();

        assertThat(session(context, started)).as("its process is gone").isNotNull();
    }

    /** Harm: what waits for an agent acts on an end while the agent works again. */
    @Test
    void anAgentStartedWhileItsSessionIsAskedHasNotEnded() throws Exception {
        final RecordingRuntime runtime = new RecordingRuntime();
        final PoreloContext context = on(runtime, runtime.state());
        final RecordingRuntime.Task task = runtime.state().tasks.get(CONTAINER);
        final Instant started = Instant.now().minusSeconds(60);
        task.exit = new AgentExit(0, started.plusSeconds(30));
        final String binary;
        try (var agents = context.agents()) {
            binary = agents.find(FixtureAgent.name()).orElseThrow().definition().binary();
        }
        runtime.state().during.put("agentExit", () -> task.processes.add(List.of(binary)));

        assertThat(session(context, started)).isNull();
    }

    /** Harm: a run started by hand that failed is shown with the success of the one before. */
    @Test
    void anAgentStartedWhileItsSessionIsAskedHasNotTheOutcomeOfTheRunBefore() throws Exception {
        final RecordingRuntime runtime = new RecordingRuntime();
        final PoreloContext context = on(runtime, runtime.state());
        final RecordingRuntime.Task task = runtime.state().tasks.get(CONTAINER);
        final Instant started = Instant.now().minusSeconds(60);
        final String binary;
        try (var agents = context.agents()) {
            binary = agents.find(FixtureAgent.name()).orElseThrow().definition().binary();
        }
        task.exit = new AgentExit(0, started.plusSeconds(30));
        runtime.state()
                .during
                .put(
                        "agentExit",
                        () -> {
                            task.exit = new AgentExit(0, Instant.now());
                            task.processes.add(List.of(binary));
                        });
        final AgentEnding.Parts real = AgentEnding.Parts.of(context);
        final AtomicReference<Clock> clock = new AtomicReference<>(Clock.systemUTC());
        final AgentEnding ending =
                new AgentEnding(
                        new AgentEnding.Parts(
                                real.commands(),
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
                                        return clock.get().instant();
                                    }
                                },
                                real.reader(),
                                real.declared(),
                                real.sessions(),
                                real.attended()));
        final List<AgentEnding.Attended> asked =
                List.of(new AgentEnding.Attended(CONTAINER, FixtureAgent.name(), started, dir));
        assertThat(ending.ofSessions(asked)).as("it runs again").isEmpty();

        runtime.state().during.clear();
        task.processes.clear();
        clock.set(Clock.offset(Clock.systemUTC(), Duration.ofSeconds(6)));

        assertThat(ending.ofSessions(asked).get(CONTAINER).error()).contains("not known");
    }

    private AgentEnding.@Nullable Ended session(final PoreloContext context, final Instant since) {
        return AgentEnding.of(context)
                .ofSessions(
                        List.of(
                                new AgentEnding.Attended(
                                        CONTAINER, FixtureAgent.name(), since, dir)))
                .get(CONTAINER);
    }
}
