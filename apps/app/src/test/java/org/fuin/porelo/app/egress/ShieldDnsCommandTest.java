package org.fuin.porelo.app.egress;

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

class ShieldDnsCommandTest {

    @TempDir Path dir;

    @Test
    void aReusedPidIsNeverEntered() {
        final List<Long> entered = new ArrayList<>();
        final ShieldDnsCommand command = resolver(false, entered);

        assertThatThrownBy(() -> command.startResolver(dir.resolve("dns.conf")))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("no longer");
        assertThat(entered).isEmpty();
    }

    @Test
    void theHeldProcessIsEntered() throws Exception {
        final List<Long> entered = new ArrayList<>();
        final ShieldDnsCommand command = resolver(true, entered);

        assertThat(command.startResolver(dir.resolve("dns.conf")).waitFor()).isZero();
        assertThat(entered).containsExactly(42L);
    }

    @Test
    void aRefusedEntryEndsTheCommandWith70AndRemovesItsConfiguration() {
        final List<Long> entered = new ArrayList<>();
        final ShieldDnsCommand command = resolver(false, entered);
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();

        final int code =
                new CommandLine(command)
                        .setOut(new PrintWriter(out, true))
                        .setErr(new PrintWriter(err, true))
                        .execute(
                                "--project",
                                "default",
                                "--pid",
                                "42",
                                "--pid-started",
                                Instant.EPOCH.plusNanos(123456789).toString());

        assertThat(code).as("refused, not thrown: %s", err).isEqualTo(70);
        assertThat(err.toString())
                .contains(
                        "porelo: the container's process is no longer the task's; the resolver"
                                + " was not started");
        assertThat(entered).isEmpty();
        final Path config =
                Path.of(
                        out.toString()
                                .lines()
                                .filter(line -> line.startsWith("config "))
                                .findFirst()
                                .orElseThrow()
                                .substring("config ".length())
                                .strip());
        assertThat(config).as("its temporary configuration is removed").doesNotExist();
    }

    @Test
    void aRuntimeWithoutTheProcessRoleRefusesTheResolverBeforeItsConfigurationIsWritten() {
        final org.fuin.porelo.runtime.recording.LackingRuntime runtime =
                org.fuin.porelo.runtime.recording.LackingRuntime.withoutProcesses();
        final ShieldDnsCommand command = new ShieldDnsCommand();
        command.setContext(
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        XdgPaths.of(TaskProcessFixture.inside(dir)::apply, dir),
                                        dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(settings -> runtime));
        final List<Long> entered = new ArrayList<>();
        command.resolver =
                (pid, config) -> {
                    entered.add(pid);
                    return List.of("true");
                };
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();

        final int code =
                new CommandLine(command)
                        .setOut(new PrintWriter(out, true))
                        .setErr(new PrintWriter(err, true))
                        .execute(
                                "--project",
                                "default",
                                "--pid",
                                "42",
                                "--pid-started",
                                Instant.EPOCH.plusNanos(123456789).toString());

        assertThat(code).as("refused: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: a resolver in a task needs the container runtime's process role,"
                                + " which this machine's runtime does not have: its tasks do not"
                                + " run as processes of this machine\n");
        assertThat(out.toString()).as("no configuration written").isEmpty();
        assertThat(entered).as("nothing entered").isEmpty();
        assertThat(runtime.state().asked).as("nothing asked of the runtime").isEmpty();
    }

    private ShieldDnsCommand resolver(final boolean holding, final List<Long> entered) {
        final TaskPid process = new TaskPid(42, Instant.EPOCH.plusNanos(123456789));
        final TaskProcessFixture processes = new TaskProcessFixture(process, () -> holding);
        final ShieldDnsCommand command = new ShieldDnsCommand();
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
        command.resolver =
                (pid, config) -> {
                    entered.add(pid);
                    return List.of("true");
                };
        new CommandLine(command)
                .parseArgs(
                        "--project", "example", "--pid", "42", "--pid-started", process.format());
        return command;
    }
}
