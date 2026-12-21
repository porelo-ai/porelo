package org.fuin.porelo.app.egress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.app.HelperStandIn;
import org.fuin.porelo.app.TaskProcessFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.container.TaskPid;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

class ShieldWatchReaderTest {

    private static final TaskPid PROCESS = new TaskPid(42, Instant.EPOCH.plusNanos(123456789));

    @TempDir Path dir;

    private ShieldWatchCommand watcher(final TaskProcessFixture processes) {
        final ShieldWatchCommand command = new ShieldWatchCommand();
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
        new CommandLine(command)
                .parseArgs(
                        "--project", "example", "--pid", "42", "--pid-started", PROCESS.format());
        return command;
    }

    @Test
    void aReusedPidIsNeverEntered() {
        final TaskProcessFixture processes = new TaskProcessFixture(PROCESS, () -> false);
        final ShieldWatchCommand command = watcher(processes);
        final List<Long> entered = new ArrayList<>();
        command.namespace =
                (pid, arguments) -> {
                    entered.add(pid);
                    return List.of("true");
                };

        assertThatThrownBy(() -> command.startReader(dir.resolve("clearance.sock")))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("no longer");
        assertThat(entered).isEmpty();
        assertThat(processes.calls).containsExactly("holds");
    }

    @Test
    void eachReaderStartChecksTheIdentityBeforeAndAfterProcessStart() throws Exception {
        final TaskProcessFixture processes = new TaskProcessFixture(PROCESS, () -> true);
        final ShieldWatchCommand command = watcher(processes);
        final List<Long> entered = new ArrayList<>();
        command.namespace =
                (pid, arguments) -> {
                    entered.add(pid);
                    return List.of("true");
                };

        for (int attempt = 0; attempt < 2; attempt++) {
            final Process reader = command.startReader(dir.resolve("clearance.sock"));
            assertThat(reader.waitFor(5, TimeUnit.SECONDS)).isTrue();
            assertThat(reader.exitValue()).isZero();
        }

        assertThat(entered).containsExactly(42L, 42L);
        assertThat(processes.calls).containsExactly("holds", "holds", "holds", "holds");
    }

    @Test
    void aReaderWhoseTaskChangedDuringProcessStartIsStoppedAndNeverRestartedUnchecked()
            throws Exception {
        final Path helpers = dir.resolve("helpers");
        final Path standIn = HelperStandIn.write(helpers, true);
        final Path pidFile = dir.resolve("reader.pid");
        final AtomicInteger checks = new AtomicInteger();
        final AtomicReference<ProcessHandle> started = new AtomicReference<>();
        final TaskProcessFixture processes =
                new TaskProcessFixture(
                        PROCESS,
                        () -> {
                            final int check = checks.getAndIncrement();
                            if (check == 0) {
                                return true;
                            }
                            if (check == 1) {
                                started.set(
                                        HelperPid.await(
                                                        pidFile,
                                                        HelperPid.deadline(Duration.ofSeconds(5)),
                                                        LimitFactors.DEFAULT)
                                                .orElseThrow(
                                                        () ->
                                                                new AssertionError(
                                                                        "the reader did not record"
                                                                                + " its pid")));
                            }
                            return false;
                        });
        final ShieldWatchCommand command = watcher(processes);
        final List<Long> entered = new ArrayList<>();
        command.namespace =
                (pid, arguments) -> {
                    entered.add(pid);
                    return List.of(standIn.toString(), "--pid-file", pidFile.toString());
                };

        try {
            assertThatThrownBy(() -> command.startReader(dir.resolve("clearance.sock")))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("no longer");
            assertThat(java.util.Objects.requireNonNull(started.get()).isAlive()).isFalse();
            assertThatThrownBy(() -> command.startReader(dir.resolve("clearance.sock")))
                    .isInstanceOf(IOException.class);
            assertThat(entered).containsExactly(42L);
            assertThat(processes.calls).containsExactly("holds", "holds", "holds");
        } finally {
            HelperStandIn.stop(helpers);
        }
    }

    @Test
    void aWatcherWithoutTheStartInstantIsRefusedByTheParser() {
        final StringWriter err = new StringWriter();
        final int code =
                new CommandLine(new ShieldWatchCommand())
                        .setErr(new PrintWriter(err, true))
                        .execute("--project", "example", "--pid", "42", "--deny-all");

        assertThat(code).isEqualTo(2);
        assertThat(err.toString()).contains("--pid-started");
    }

    @Test
    void aRuntimeWithoutTheProcessRoleRefusesTheWatcherBeforeAnythingIsMade() {
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final Path socket = dir.resolve("clearance.sock");
        final Path pidFile = dir.resolve("watcher.pid");
        final Path journal = dir.resolve("clearance.journal");
        final org.fuin.porelo.runtime.recording.LackingRuntime runtime =
                org.fuin.porelo.runtime.recording.LackingRuntime.withoutProcesses();
        final ShieldWatchCommand command = new ShieldWatchCommand();
        command.setContext(
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        XdgPaths.of(TaskProcessFixture.inside(dir)::apply, dir),
                                        dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(settings -> runtime));

        final int code =
                new CommandLine(command)
                        .setOut(new PrintWriter(out, true))
                        .setErr(new PrintWriter(err, true))
                        .execute(
                                "--project",
                                "example",
                                "--pid",
                                "42",
                                "--pid-started",
                                PROCESS.format(),
                                "--socket",
                                socket.toString(),
                                "--journal",
                                journal.toString(),
                                "--pid-file",
                                pidFile.toString(),
                                "--deny-all");

        assertThat(code).as("refused: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: a clearance watcher needs the container runtime's process role,"
                                + " which this machine's runtime does not have: its tasks do not"
                                + " run as processes of this machine\n");
        assertThat(out.toString()).as("nothing said started").isEmpty();
        assertThat(socket).as("no socket is made").doesNotExist();
        assertThat(pidFile).as("no pid file is written").doesNotExist();
        assertThat(journal).as("no journal is opened").doesNotExist();
        assertThat(runtime.state().asked).as("nothing asked of the runtime").isEmpty();
    }

    @Test
    void aStartInstantThatIsNoInstantIsAUsageErrorBeforeAnythingIsMade() {
        final StringWriter err = new StringWriter();
        final Path socket = dir.resolve("clearance.sock");
        final Path pidFile = dir.resolve("watcher.pid");
        final ShieldWatchCommand command = watcher(new TaskProcessFixture(PROCESS, () -> true));

        final int code =
                new CommandLine(command)
                        .setErr(new PrintWriter(err, true))
                        .execute(
                                "--project",
                                "example",
                                "--pid",
                                "42",
                                "--pid-started",
                                "yesterday",
                                "--socket",
                                socket.toString(),
                                "--pid-file",
                                pidFile.toString(),
                                "--deny-all");

        assertThat(code).as("a usage error: %s", err).isEqualTo(64);
        assertThat(err.toString()).contains("porelo: --pid-started 'yesterday'");
        assertThat(socket).as("no socket is made").doesNotExist();
        assertThat(pidFile).as("no pid file is written").doesNotExist();
    }
}
