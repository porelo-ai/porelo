package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.fuin.porelo.agent.api.AgentEnd;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.AgentEnding;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.taskstate.TaskDone;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.container.AgentExit;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A run's failure is an outcome; a finished run alone declares no completion. */
class TaskInventoryEndedTest {
    private static final String TASK = "porelo-uc-work";
    private static final Instant NOW = Instant.parse("2026-11-10T12:00:00Z");
    @TempDir Path dir;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void onlyAnUnfinishedRunDerivesAnOutcomeWhenNothingWasDeclared(boolean finished)
            throws Exception {
        // Treating a failed run as finished, or a successful run as declared done, misdirects a
        // service.
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final FakeCommandRunner runner =
                new FakeCommandRunner()
                        .answering("ps", TASK + "\tUp 4 minutes\t1788500000\t0\tuc\tguarded\n")
                        .answering("git status", "0 0");
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final Path state = Files.createDirectories(context.paths().tasks().containerState(TASK));
        new TaskProfile(
                        TaskProfile.VERSION,
                        "example",
                        TaskMode.UNATTENDED,
                        "work",
                        null,
                        "2026-11-10T11:50:00Z",
                        "prompt")
                .writeTo(state);
        final Instant at = NOW.minusSeconds(120);
        Files.setLastModifiedTime(
                Files.writeString(state.resolve("task.log"), "ended\n"), FileTime.from(at));
        final String error = finished ? "" : "Provider refused the run";
        final AgentEnding ending =
                new AgentEnding(
                        new org.fuin.porelo.runtime.Podman(runner),
                        Clock.fixed(NOW, ZoneOffset.UTC),
                        (agent, lines) -> new AgentEnd(finished, error, AgentEnd.AGENT, null));
        final TaskInventory inventory =
                new TaskInventory(TaskInventory.Parts.of(context), null, ending);
        final Map<String, Object> task = inventory.tasks().getFirst().asMap();
        if (finished) {
            assertThat(task)
                    .as("a finished run did not declare its work done")
                    .doesNotContainKey("ended");
        } else {
            assertThat(task.get("ended"))
                    .as("the service reads the run's failure without parsing its answer")
                    .isEqualTo(Map.of("outcome", "FAILED", "why", error, "at", at.toString()));
        }
        new TaskDone(context.paths()).record(TASK, TaskDone.Outcome.BLOCKED, "Waiting for review");
        assertThat((Map<?, ?>) inventory.tasks().getFirst().asMap().get("ended"))
                .as("the task's own declaration takes precedence over its run")
                .isNotNull()
                .satisfies(
                        ended -> {
                            assertThat(ended.get("outcome"))
                                    .as("declared outcome")
                                    .isEqualTo("BLOCKED");
                            assertThat(ended.get("why"))
                                    .as("declared reason")
                                    .isEqualTo("Waiting for review");
                        });
    }

    /** Harm: whoever waits for an attended agent waits for good, its program having ended. */
    @Test
    void anAttendedAgentThatLeftItsShellHasEndedAndOnlySinceItsContainerStarted() throws Exception {
        final Map<String, Object> working = attended(null, TaskMode.AGENT);
        assertThat(working.get("activity")).as("its agent may still run").isNotEqualTo("ENDED");
        assertThat(working).doesNotContainKey("agentEnded");

        final Instant at = NOW.minusSeconds(60);
        final Map<String, Object> killed = attended(new AgentExit(143, at), TaskMode.AGENT);
        assertThat(killed).containsEntry("activity", "ENDED").containsEntry("running", true);
        assertThat((Map<?, ?>) killed.get("agentEnded"))
                .satisfies(
                        ended -> {
                            assertThat(ended.get("at")).isEqualTo(at.toString());
                            assertThat(ended.get("finished")).isEqualTo(false);
                            assertThat((String) ended.get("error")).contains("143");
                        });

        assertThat(attended(new AgentExit(143, Instant.EPOCH), TaskMode.AGENT).get("activity"))
                .as("an end from before the container started is an earlier run's")
                .isNotEqualTo("ENDED");
        assertThat(attended(new AgentExit(0, at), TaskMode.SHELL).get("activity"))
                .as("a shell task has no agent to end")
                .isNotEqualTo("ENDED");
    }

    private Map<String, Object> attended(final @Nullable AgentExit exit, final TaskMode mode)
            throws Exception {
        final FakeCommandRunner runner =
                new FakeCommandRunner()
                        .answering("ps", TASK + "\tUp 4 minutes\t1788500000\t0\tuc\tguarded\n")
                        .answering("git status", "0 0");
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final Path state = Files.createDirectories(context.paths().tasks().containerState(TASK));
        new TaskProfile(
                        TaskProfile.VERSION,
                        "example",
                        mode,
                        "work",
                        null,
                        "2026-11-10T11:50:00Z",
                        "prompt")
                .writeTo(state);
        final AgentEnding ending =
                new AgentEnding(
                        new AgentEnding.Parts(
                                context::commands,
                                Clock.fixed(NOW, ZoneOffset.UTC),
                                (agent, lines) -> null,
                                agent -> null,
                                container -> {},
                                (container, agent) -> new AgentEnding.Session(false, exit)));
        return new TaskInventory(TaskInventory.Parts.of(context), null, ending)
                .tasks()
                .getFirst()
                .asMap();
    }
}
