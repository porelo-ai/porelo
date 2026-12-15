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
