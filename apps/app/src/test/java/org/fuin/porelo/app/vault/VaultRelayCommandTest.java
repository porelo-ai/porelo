package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.TaskProcessFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.container.TaskPid;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

class VaultRelayCommandTest {

    @TempDir Path dir;

    @Test
    void aReusedPidNeverReachesTheTaskRoot() {
        final List<Path> opened = new ArrayList<>();
        final VaultRelayCommand command = relay(false, opened);

        assertThatThrownBy(() -> command.bindInTask(42, "/run/porelo/relay.sock"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("no longer");
        assertThat(opened).isEmpty();
    }

    @Test
    void aHeldProcessReachesOnlyItsOwnRoot() {
        final List<Path> opened = new ArrayList<>();
        final VaultRelayCommand command = relay(true, opened);

        assertThatThrownBy(() -> command.bindInTask(42, "/run/porelo/relay.sock"))
                .isInstanceOf(IOException.class)
                .hasMessage("bind reached");
        assertThat(opened).containsExactly(Path.of("/proc/42/root"));
    }

    @Test
    void bindingInATaskWithoutTheStartInstantIsRefused() {
        final StringWriter err = new StringWriter();
        final int code =
                new CommandLine(new VaultRelayCommand())
                        .setErr(new PrintWriter(err, true))
                        .execute(
                                "--bind-in",
                                "42",
                                "--at",
                                "/run/porelo/relay.sock",
                                "--socket",
                                dir.resolve("broker.sock").toString());

        assertThat(code).isEqualTo(64);
        assertThat(err.toString()).contains("--pid-started");
    }

    @Test
    void aRuntimeWithoutTheProcessRoleRefusesASocketInTheTaskBeforeAnythingIsBound() {
        final org.fuin.porelo.runtime.recording.LackingRuntime runtime =
                org.fuin.porelo.runtime.recording.LackingRuntime.withoutProcesses();
        final VaultRelayCommand command = new VaultRelayCommand();
        command.setContext(
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        XdgPaths.of(TaskProcessFixture.inside(dir)::apply, dir),
                                        dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(settings -> runtime));
        final List<Path> opened = new ArrayList<>();
        command.bind =
                (root, at) -> {
                    opened.add(root);
                    throw new IOException("bind reached");
                };
        final Path pidFile = dir.resolve("relay.pid");
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();

        final int code =
                new CommandLine(command)
                        .setOut(new PrintWriter(out, true))
                        .setErr(new PrintWriter(err, true))
                        .execute(
                                "--bind-in",
                                "42",
                                "--at",
                                "/run/porelo/relay.sock",
                                "--pid-started",
                                Instant.EPOCH.plusNanos(123456789).toString(),
                                "--socket",
                                dir.resolve("broker.sock").toString(),
                                "--pid-file",
                                pidFile.toString());

        assertThat(code).as("refused: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: a socket bound in a task needs the container runtime's process"
                                + " role, which this machine's runtime does not have: its tasks do"
                                + " not run as processes of this machine\n");
        assertThat(opened).as("no task root reached").isEmpty();
        assertThat(out.toString()).as("nothing relayed").isEmpty();
        assertThat(pidFile).as("no pid recorded").doesNotExist();
        assertThat(runtime.state().asked).as("nothing asked of the runtime").isEmpty();
    }

    private VaultRelayCommand relay(final boolean holding, final List<Path> opened) {
        final TaskPid process = new TaskPid(42, Instant.EPOCH.plusNanos(123456789));
        final TaskProcessFixture processes = new TaskProcessFixture(process, () -> holding);
        final VaultRelayCommand command = new VaultRelayCommand();
        command.setContext(
                processes.on(
                        new PoreloContext(
                                        new FakeCommandRunner(),
                                        new PoreloPaths(
                                                XdgPaths.of(
                                                        org.fuin.porelo.app.TaskProcessFixture
                                                                        .inside(dir)
                                                                ::apply,
                                                        dir),
                                                dir.resolve("bin")),
                                        args -> 0)
                                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)));
        command.bind =
                (root, at) -> {
                    opened.add(root);
                    throw new IOException("bind reached");
                };
        new CommandLine(command)
                .parseArgs(
                        "--bind-in",
                        "42",
                        "--at",
                        "/run/porelo/relay.sock",
                        "--pid-started",
                        process.format(),
                        "--socket",
                        dir.resolve("broker.sock").toString());
        return command;
    }
}
