package org.fuin.porelo.wire;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class NoNewPrivilegesTest {

    @Test
    void aRecordedProtectedCommandKeepsOneLauncher() {
        final List<String> protectedCommand = NoNewPrivileges.around(List.of("echo", "marker"));
        assertThat(NoNewPrivileges.around(protectedCommand)).isEqualTo(protectedCommand);
    }

    @Test
    void theCheckedLauncherPrecedesEveryArgumentVerbatim() {
        assertThat(NoNewPrivileges.around(List.of("echo", "marker")))
                .containsExactly(
                        SystemProgram.find("setpriv").toString(),
                        "--no-new-privs",
                        "--",
                        "echo",
                        "marker");
    }

    @Test
    void missingHardeningNeverReturnsAnUnprotectedCommand() {
        assertThatThrownBy(
                        () ->
                                NoNewPrivileges.prefix(
                                        name -> {
                                            throw new UncheckedIOException(
                                                    new SystemProgram.Missing(name, List.of()));
                                        }))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("setpriv");
    }

    @Test
    void aRealChildHasNoNewPrivileges() throws Exception {
        final ProcessBuilder builder =
                new ProcessBuilder(NoNewPrivileges.around(List.of("cat", "/proc/self/status")));
        final Process child = builder.redirectErrorStream(true).start();
        try {
            assertThat(child.waitFor(10, TimeUnit.SECONDS)).as("child ended").isTrue();
            final String output =
                    new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(output).containsPattern("(?m)^NoNewPrivs:\\s+1$");
            assertThat(child.exitValue()).isZero();
        } finally {
            assertThat(child.destroyForcibly().waitFor(10, TimeUnit.SECONDS))
                    .as("child cleaned up")
                    .isTrue();
        }
    }

    @Test
    void sudoRefusesToGainPrivileges() throws Exception {
        assumeTrue(Files.isExecutable(Path.of("/usr/bin/sudo")), "sudo is not installed");
        assumeTrue(
                !"root".equals(System.getProperty("user.name")),
                "sudo refusal requires an unprivileged user");
        final ProcessBuilder builder =
                new ProcessBuilder(NoNewPrivileges.around(List.of("/usr/bin/sudo", "-n", "true")));
        builder.environment().put("LC_ALL", "C");
        final Process child = builder.redirectErrorStream(true).start();
        try {
            assertThat(child.waitFor(10, TimeUnit.SECONDS)).as("sudo ended").isTrue();
            final String output =
                    new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(child.exitValue()).isNotZero();
            assertThat(output).contains("sudo:", "no new privileges");
        } finally {
            assertThat(child.destroyForcibly().waitFor(10, TimeUnit.SECONDS))
                    .as("child cleaned up")
                    .isTrue();
        }
    }
}
