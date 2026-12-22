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

    @Test
    void aSocketBoundAsTheRunEndedIsUnlinkedAndTheRelayFails() throws Exception {
        // The root was confirmed before the bind, and the run ended while the path was resolved:
        // the socket may lie in another task's filesystem, so it is taken away again.
        final java.util.concurrent.atomic.AtomicInteger asked =
                new java.util.concurrent.atomic.AtomicInteger();
        final VaultRelayCommand command =
                relay(() -> asked.getAndIncrement() == 0, new ArrayList<>());
        final Path bound = dir.resolve("relay.sock");
        final List<java.nio.channels.ServerSocketChannel> channels = new ArrayList<>();
        command.bind =
                (root, at) -> {
                    final java.nio.channels.ServerSocketChannel channel =
                            java.nio.channels.ServerSocketChannel.open(
                                    java.net.StandardProtocolFamily.UNIX);
                    channel.bind(java.net.UnixDomainSocketAddress.of(bound));
                    channels.add(channel);
                    return channel;
                };

        assertThatThrownBy(() -> command.bindInTask(42, "/run/porelo/relay.sock"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("may have touched another task's filesystem");
        assertThat(bound).as("the bound socket is unlinked").doesNotExist();
        assertThat(channels)
                .singleElement()
                .satisfies(channel -> assertThat(channel.isOpen()).as("and closed").isFalse());
        assertThat(asked.get()).as("asked before and after the bind, never again").isEqualTo(2);
    }

    @Test
    void aPathThatNamesAnotherFileOnceTheRunEndedIsLeftAlone() throws Exception {
        // Between the bind and the unlink the path came to name another file, perhaps another
        // task's: only the socket this relay bound is ever unlinked.
        final Path bound = dir.resolve("relay.sock");
        final java.util.concurrent.atomic.AtomicInteger asked =
                new java.util.concurrent.atomic.AtomicInteger();
        final VaultRelayCommand command =
                relay(
                        () -> {
                            if (asked.getAndIncrement() == 0) {
                                return true;
                            }
                            try {
                                java.nio.file.Files.delete(bound);
                                java.nio.file.Files.writeString(bound, "another file");
                            } catch (final IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                            return false;
                        },
                        new ArrayList<>());
        command.bind =
                (root, at) -> {
                    final java.nio.channels.ServerSocketChannel channel =
                            java.nio.channels.ServerSocketChannel.open(
                                    java.net.StandardProtocolFamily.UNIX);
                    channel.bind(java.net.UnixDomainSocketAddress.of(bound));
                    return channel;
                };

        assertThatThrownBy(() -> command.bindInTask(42, "/run/porelo/relay.sock"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("the socket was left")
                .hasMessageContaining("now names another file");
        assertThat(java.nio.file.Files.readString(bound))
                .as("the other file is untouched")
                .isEqualTo("another file");
    }

    @Test
    void aRelayNotReleasedByItsStarterListensBindsAndRecordsNothing() throws Exception {
        final int port;
        try (java.net.ServerSocket probe =
                new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        }
        final List<Path> opened = new ArrayList<>();
        final TaskPid process = new TaskPid(42, Instant.EPOCH.plusNanos(123456789));
        final TaskProcessFixture processes = new TaskProcessFixture(process, () -> true);
        // Its starter found the run ended once it joined: the input ends at the gate.
        final VaultRelayCommand command =
                new VaultRelayCommand(new java.io.ByteArrayInputStream(new byte[0]));
        command.setContext(
                processes.on(
                        new PoreloContext(
                                        new FakeCommandRunner(),
                                        new PoreloPaths(
                                                XdgPaths.of(
                                                        TaskProcessFixture.inside(dir)::apply, dir),
                                                dir.resolve("bin")),
                                        args -> 0)
                                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)));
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
                                "--listen",
                                String.valueOf(port),
                                "--pid",
                                "42",
                                "--bind-in",
                                "42",
                                "--at",
                                "/run/porelo/relay.sock",
                                "--pid-started",
                                process.format(),
                                "--socket",
                                dir.resolve("broker.sock").toString(),
                                "--pid-file",
                                pidFile.toString());

        assertThat(code).isEqualTo(org.fuin.porelo.shield.JoinGate.REFUSED);
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: "
                                + org.fuin.porelo.shield.JoinGate.NOT_RELEASED
                                + System.lineSeparator());
        assertThat(out.toString().strip())
                .as("it said it joined and relays nothing")
                .isEqualTo(org.fuin.porelo.shield.JoinGate.JOINED);
        assertThat(opened).as("no task root reached").isEmpty();
        assertThat(pidFile).as("no pid recorded").doesNotExist();
        assertThat(processes.calls).as("the starter confirms, not the relay").isEmpty();
        try (java.net.ServerSocket free =
                new java.net.ServerSocket(port, 1, java.net.InetAddress.getLoopbackAddress())) {
            assertThat(free.getLocalPort()).as("nothing listens on the port").isEqualTo(port);
        }
    }

    @Test
    void aPortRelayToldTheProcessWithoutItsStartIsRefused() {
        final StringWriter err = new StringWriter();
        final int code =
                new CommandLine(
                                new VaultRelayCommand(
                                        new java.io.ByteArrayInputStream(new byte[0])))
                        .setErr(new PrintWriter(err, true))
                        .execute(
                                "--listen",
                                "1",
                                "--pid",
                                "42",
                                "--socket",
                                dir.resolve("broker.sock").toString());

        assertThat(code).isEqualTo(64);
        assertThat(err.toString()).contains("--pid-started");
    }

    private VaultRelayCommand relay(final boolean holding, final List<Path> opened) {
        return relay(() -> holding, opened);
    }

    private VaultRelayCommand relay(
            final java.util.function.BooleanSupplier holding, final List<Path> opened) {
        final TaskPid process = new TaskPid(42, Instant.EPOCH.plusNanos(123456789));
        final TaskProcessFixture processes = new TaskProcessFixture(process, holding);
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
