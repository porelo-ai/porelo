package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.base.Mailbox;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.SystemProgram;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FilterStartHardeningTest {

    @TempDir Path directory;

    private Command command(String starter, String input) throws IOException {
        final Path payload = directory.resolve("filter");
        Files.writeString(payload, "#!/bin/sh\nexec " + input + "\n");
        Files.setPosixFilePermissions(payload, PosixFilePermissions.fromString("rwx------"));
        if ("inbound".equals(starter)) {
            return InboundFilterRun.command(
                    payload, LimitFactors.DEFAULT, directory.resolve("check"));
        }
        final List<Command> seen = new ArrayList<>();
        final FakeCommandRunner runner =
                new FakeCommandRunner() {
                    @Override
                    public CommandResult run(Command command) {
                        seen.add(command);
                        return super.run(command);
                    }
                };
        if ("screen".equals(starter)) {
            runner.answering("--screen", "a.txt\tACCEPTED\n");
            FilterScreen.screen(
                    runner, payload, LimitFactors.DEFAULT, Map.of("a.txt", "marker"), directory);
        } else {
            final Mailbox mailbox = new Mailbox(directory.resolve("mail"));
            mailbox.create();
            runner.answering(payload.toString(), "");
            new MessageFiltering(runner, payload, LimitFactors.DEFAULT).run(mailbox, false);
        }
        return seen.getFirst();
    }

    @ParameterizedTest
    @ValueSource(strings = {"mailbox", "inbound", "screen"})
    void everyFilterStartsUnderHardening(String starter) throws IOException {
        assertThat(command(starter, "echo marker").arguments())
                .startsWith(
                        SystemProgram.find("setpriv").toString(),
                        "--no-new-privs",
                        "--",
                        directory.resolve("filter").toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"mailbox", "inbound", "screen"})
    void everyFilterSetsTheKernelFlag(String starter) throws Exception {
        final ProcessBuilder builder =
                new ProcessBuilder(command(starter, "cat /proc/self/status").arguments());
        assertThat(builder.command()).contains("--no-new-privs");
        final Process child = builder.redirectErrorStream(true).start();
        try {
            assertThat(child.waitFor(10, TimeUnit.SECONDS)).isTrue();
            assertThat(new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
                    .containsPattern("(?m)^NoNewPrivs:\\s+1$");
            assertThat(child.exitValue()).isZero();
        } finally {
            assertThat(child.destroyForcibly().waitFor(10, TimeUnit.SECONDS))
                    .as("child cleaned up")
                    .isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"mailbox", "inbound", "screen"})
    void everyFilterMakesSudoRefuse(String starter) throws Exception {
        assumeTrue(Files.isExecutable(Path.of("/usr/bin/sudo")), "sudo is not installed");
        assumeTrue(
                !"root".equals(System.getProperty("user.name")),
                "sudo refusal requires an unprivileged user");
        final ProcessBuilder builder =
                new ProcessBuilder(command(starter, "/usr/bin/sudo -n true").arguments());
        assertThat(builder.command()).contains("--no-new-privs");
        builder.environment().put("LC_ALL", "C");
        final Process child = builder.redirectErrorStream(true).start();
        try {
            assertThat(child.waitFor(10, TimeUnit.SECONDS)).isTrue();
            assertThat(new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
                    .contains("sudo:", "no new privileges");
            assertThat(child.exitValue()).isNotZero();
        } finally {
            assertThat(child.destroyForcibly().waitFor(10, TimeUnit.SECONDS))
                    .as("child cleaned up")
                    .isTrue();
        }
    }
}
