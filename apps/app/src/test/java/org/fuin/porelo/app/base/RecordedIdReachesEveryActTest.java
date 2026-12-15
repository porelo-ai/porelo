package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.AgentEnding;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The task runner and the agent's ending act through the context's runtime: on the container id
 * Porelo recorded, never on a container that was made again under the task's name.
 */
class RecordedIdReachesEveryActTest {

    private static final String TASK = "porelo-p-t";

    private static final String RECORDED = "a1b2c3d4e5f6";

    @TempDir private Path dir;

    private final FakeCommandRunner runner =
            new FakeCommandRunner().answering("{{.State.Pid}}", "4242");

    @Test
    void theTaskRunnerActsOnTheRecordedIdAndNeverOnTheName() throws IOException {
        final PoreloContext context = context();

        context.processes().processOf(TASK);
        TaskRunner.of(context).remove(TASK);

        assertThat(runner.lines())
                .as("every act names the recorded id")
                .isNotEmpty()
                .noneMatch(line -> line.endsWith(" " + TASK));
        assertThat(runner.lines())
                .anyMatch(line -> line.contains(" rm ") && line.contains(RECORDED));
    }

    @Test
    void theAgentsEndingAsksTheCensusOfTheRecordedContainer() throws IOException {
        final PoreloContext context = context();
        final Path log = Files.writeString(dir.resolve("task.log"), "{\"type\":\"agent_end\"}\n");
        Files.setLastModifiedTime(
                log,
                java.nio.file.attribute.FileTime.from(java.time.Instant.now().minusSeconds(120)));

        // The agent says its turn ended, so the ending asks the workspace's census.
        new AgentEnding(
                        context.withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN).runtime(),
                        Clock.systemUTC(),
                        (agent, lines) ->
                                new org.fuin.porelo.agent.api.AgentEnd(
                                        true, "", org.fuin.porelo.agent.api.AgentEnd.AGENT, null))
                .about(TASK, true, "example", dir);

        assertThat(runner.lines())
                .filteredOn(line -> line.contains(" exec "))
                .as("the census goes to the recorded id")
                .hasSize(1)
                .allMatch(line -> line.contains(" " + RECORDED + " "))
                .noneMatch(line -> line.contains(TASK));
    }

    @Test
    void aTaskPoreloHoldsNoIdForIsRefusedAndNothingIsAsked() throws IOException {
        final PoreloContext context = context();

        assertThatThrownBy(() -> context.processes().processOf("porelo-p-unrecorded"))
                .isInstanceOf(org.fuin.porelo.runtime.NotATaskException.class);
        assertThat(runner.lines()).as("nothing is asked by the name").isEmpty();
    }

    private PoreloContext context() throws IOException {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .recognizingTasks();
        Sidecar.recordId(context.paths().tasks().containerState(TASK), RECORDED);
        return context;
    }
}
