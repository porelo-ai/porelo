package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.LoopbackMapping;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The settings each place that makes a container runtime gives it, pinned by what podman is asked:
 * a runtime made anywhere else must still act on what Porelo recorded and wait as the account's
 * factors say.
 */
class RuntimeSettingsReachTest {

    @TempDir private Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    @Test
    void theContextsRuntimeActsOnTheRecordedIdAndStopsWithTheFactorsGrace() throws IOException {
        final PoreloContext context =
                context().recognizingTasks().withLimits(LimitFactors.parse("machines=2"));
        Sidecar.recordId(context.paths().tasks().containerState("porelo-p-real"), "a1b2c3d4e5f6");

        context.withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                .containers()
                .stop("porelo-p-real");

        assertThat(runner.only(" stop ").arguments())
                .containsExactly("podman", "stop", "--time", "10", "a1b2c3d4e5f6");
    }

    @Test
    void theContextsRuntimeStartsAContainerWithTheMachinesNetworkConfiguration()
            throws IOException {
        final PoreloContext context = context().recognizingTasks();
        Sidecar.recordId(context.paths().tasks().containerState("porelo-p-real"), "a1b2c3d4e5f6");

        context.withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                .containers()
                .start("porelo-p-real");

        assertThat(runner.only(" start ").environment())
                .containsEntry(
                        LoopbackMapping.VARIABLE,
                        context.paths().egress().networkConfiguration().toString());
    }

    @Test
    void theTaskRunnersRuntimeStopsTheRecordedIdWithTheFactorsGrace() throws IOException {
        final PoreloContext context =
                context().recognizingTasks().withLimits(LimitFactors.parse("machines=2"));
        Sidecar.recordId(context.paths().tasks().containerState("porelo-p-real"), "a1b2c3d4e5f6");

        TaskRunner.of(context).remove("porelo-p-real");

        assertThat(runner.only(" stop ").arguments())
                .containsExactly("podman", "stop", "--time", "10", "a1b2c3d4e5f6");
    }

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }
}
