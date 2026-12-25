package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.PlantedLog;
import org.fuin.porelo.app.TaskProcessFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.runtime.Podman;
import org.fuin.porelo.runtime.TestRuntimes;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the gate and the workspace say once they fail while the vault is shut, as one locked during
 * a start is. Harm guarded: a log is said with a value of the vault nobody could look for.
 */
class ShutVaultLogTest {

    private static final String CONTAINER = "porelo-uc-example";

    @TempDir Path dir;

    private final StringWriter err = new StringWriter();

    private PoreloContext context;

    private TaskWorkspace workspace;

    @BeforeEach
    void aTaskBesideAShutVault() throws Exception {
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        XdgPaths.of(TaskProcessFixture.inside(dir)::apply, dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(TestRuntimes.PODMAN)
                        .withLimits(LimitFactors.parse("services=0.1,machines=0.1"));
        Files.createDirectories(context.paths().tasks().containerState(CONTAINER));
        PlantedLog.store(context);
        workspace =
                TaskWorkspace.gated(
                        new GitGate(
                                new FakeCommandRunner(),
                                dir.resolve("mirror.git"),
                                GateMode.GATEKEEPING,
                                null),
                        "127.0.0.1");
        workspace.listensOn(41234);
    }

    @Test
    void theGatesLogIsNotShown() throws Exception {
        final GateWiring wiring =
                new GateWiring(
                        context,
                        (name, command, environment, phase) -> {},
                        dir.resolve("project.yml"),
                        null,
                        null,
                        builder ->
                                builder.command("/bin/sh", "-c", PlantedLog.shell() + "\nexit 2")
                                        .start());

        final boolean started =
                wiring.startGate(
                        TaskRunner.of(context),
                        workspace,
                        CONTAINER,
                        "example",
                        ProjectReader.read(
                                new StringReader(
                                        """
                                        project:
                                          name: uc
                                          security_class: guarded
                                        image:
                                          from: ubuntu:24.04
                                        """),
                                "test"),
                        null,
                        null,
                        new PrintWriter(Writer.nullWriter()),
                        new PrintWriter(err, true));

        assertThat(started).isFalse();
        assertThat(err.toString()).contains("the git gate did not come up");
        PlantedLog.assertNotShownWhileShut(err.toString());
    }

    @Test
    void theWorkspacesLogIsNotShown() throws Exception {
        final Path podman = dir.resolve("container-says");
        Files.writeString(podman, "#!/bin/sh\n" + PlantedLog.shell() + "\nexit 1\n");
        podman.toFile().setExecutable(true);
        final String named = System.getProperty(Podman.NAMED);
        System.setProperty(Podman.NAMED, podman.toString());
        try {
            assertThat(
                            new WorkspaceSetup(context, "example", null)
                                    .prepareWorkspace(
                                            TaskRunner.of(context),
                                            workspace,
                                            CONTAINER,
                                            Map.of(),
                                            new PrintWriter(Writer.nullWriter()),
                                            new PrintWriter(err, true)))
                    .isFalse();
        } finally {
            if (named == null) {
                System.clearProperty(Podman.NAMED);
            } else {
                System.setProperty(Podman.NAMED, named);
            }
        }

        assertThat(err.toString()).contains("could not prepare the workspace");
        PlantedLog.assertNotShownWhileShut(err.toString());
    }
}
