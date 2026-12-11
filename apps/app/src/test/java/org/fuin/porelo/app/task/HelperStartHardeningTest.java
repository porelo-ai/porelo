package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Stream;
import org.fuin.porelo.wire.SystemProgram;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class HelperStartHardeningTest {

    static Stream<Arguments> starters() {
        return Stream.of(
                starter(
                        "credential broker",
                        command -> CredentialWiring.builder("test", "vault", command)),
                starter(
                        "repository broker",
                        command -> CredentialWiring.builder("test", "repository-broker", command)),
                starter(
                        "credential relay",
                        command -> CredentialWiring.builder("test", "relay", command)),
                starter(
                        "repository relay",
                        command -> CredentialWiring.builder("test", "repository-relay", command)),
                starter("builds", command -> BuildsWiring.builder("test", command)),
                starter("clearance", command -> ClearanceWiring.builder("test", command)),
                starter("gate", command -> GateWiring.builder("test", command)),
                starter("MCP", command -> McpWiring.builder("test", command)),
                starter(
                        "resumed helper",
                        command -> TaskResumer.builder("test", "vault", command)));
    }

    private static Arguments starter(String name, Function<List<String>, ProcessBuilder> builder) {
        return Arguments.of(name, builder);
    }

    @ParameterizedTest(name = "{0}: argv")
    @MethodSource("starters")
    void everyStarterRequiresHardeningBeforeTheExecutable(
            String name, Function<List<String>, ProcessBuilder> starter) {
        assertThat(starter.apply(List.of("echo", "marker")).command())
                .as(name)
                .endsWith(
                        SystemProgram.find("setpriv").toString(),
                        "--no-new-privs",
                        "--",
                        "echo",
                        "marker");
    }

    @ParameterizedTest(name = "{0}: kernel flag")
    @MethodSource("starters")
    void everyStarterSetsTheKernelFlag(String name, Function<List<String>, ProcessBuilder> starter)
            throws Exception {
        final ProcessBuilder builder = starter.apply(List.of("cat", "/proc/self/status"));
        assertThat(builder.command()).contains("--no-new-privs");
        final Process child = builder.redirectErrorStream(true).start();
        try {
            assertThat(child.waitFor(10, TimeUnit.SECONDS)).as(name).isTrue();
            final String output =
                    new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(output).as(name).containsPattern("(?m)^NoNewPrivs:\\s+1$");
            assertThat(child.exitValue()).as(name).isZero();
        } finally {
            assertThat(child.destroyForcibly().waitFor(10, TimeUnit.SECONDS))
                    .as("child cleaned up")
                    .isTrue();
        }
    }

    @ParameterizedTest(name = "{0}: sudo refusal")
    @MethodSource("starters")
    void everyStarterMakesSudoRefusePrivilegeGain(
            String name, Function<List<String>, ProcessBuilder> starter) throws Exception {
        assumeTrue(Files.isExecutable(Path.of("/usr/bin/sudo")), "sudo is not installed");
        assumeTrue(
                !"root".equals(System.getProperty("user.name")),
                "sudo refusal requires an unprivileged user");
        final ProcessBuilder builder = starter.apply(List.of("/usr/bin/sudo", "-n", "true"));
        assertThat(builder.command()).contains("--no-new-privs");
        builder.environment().put("LC_ALL", "C");
        final Process child = builder.redirectErrorStream(true).start();
        try {
            assertThat(child.waitFor(10, TimeUnit.SECONDS)).as(name).isTrue();
            final String output =
                    new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(child.exitValue()).as(name).isNotZero();
            assertThat(output).as(name).contains("sudo:", "no new privileges");
        } finally {
            assertThat(child.destroyForcibly().waitFor(10, TimeUnit.SECONDS))
                    .as("child cleaned up")
                    .isTrue();
        }
    }
}
