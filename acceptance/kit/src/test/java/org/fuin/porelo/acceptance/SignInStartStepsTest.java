package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Checks the real shell interpretation of the acceptance login poll without a machine. */
class SignInStartStepsTest {
    @Test
    void thePollLooksUpTheActualLoginName(@TempDir Path dir) throws Exception {
        // Quoting the name as data would poll another container forever instead of completing
        // sign-in.
        final Path called = dir.resolve("called");
        final Path podman = dir.resolve("podman");
        // The stand-in asks here what the poll asks inside the container, where a login waits.
        final Path login = dir.resolve("porelo-stub-cli");
        Files.writeString(login, "read answer\n");
        Files.writeString(
                podman,
                """
                #!/bin/sh
                [ "$1" = exec ] || exit 125
                printf '%s' "$2" > "$B534_CALL"
                shift 2
                exec "$@"
                """);
        podman.toFile().setExecutable(true);
        final Process waiting =
                new ProcessBuilder("sh", login.toString(), "login", "--wait-for-input").start();
        final String name = "porelo-login-1000000000001";
        final ProcessBuilder command =
                new ProcessBuilder("sh", "-c", SignInStartSteps.awaitingSignIn(name));
        command.environment().put("PATH", dir + ":" + System.getenv("PATH"));
        command.environment().put("B534_CALL", called.toString());
        final Process process = command.start();
        try {
            assertThat(process.waitFor(3, TimeUnit.SECONDS))
                    .as("the fixture poll is bounded")
                    .isTrue();
            assertThat(process.exitValue())
                    .as(new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
                    .isZero();
            assertThat(called)
                    .as("the poll must address the actual container, without literal quotes")
                    .hasContent(name);
        } finally {
            waiting.destroyForcibly();
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        }
    }

    @Test
    void readsTheStubsDefaultProviderFromItsOwnEntry() {
        final JsonAnswer agents = Recorded.parsed(Recorded.answer("agents.json"));

        assertThat(SignInStartSteps.defaultProvider(AgentsAnswer.entry(agents, AgentsAnswer.STUB)))
                .as("the stub's, not the first agent's")
                .isEqualTo("provider-a");
    }

    @Test
    void theAgentsReaderFailsNamingAFieldTheAnswerLost() {
        final JsonAnswer agents =
                Recorded.parsed(Recorded.without("agents.json", "defaultProvider"));

        assertThatThrownBy(
                        () ->
                                SignInStartSteps.defaultProvider(
                                        AgentsAnswer.entry(agents, AgentsAnswer.STUB)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("has no agents[1].defaultProvider");
    }

    @Test
    void anAgentWithoutAProviderOrAMissingAgentFailsSaySo() {
        final JsonAnswer agents =
                Recorded.parsed(
                        Recorded.answer("agents.json")
                                .replace(
                                        "\"defaultProvider\":\"provider-a\"",
                                        "\"defaultProvider\":null"));

        assertThatThrownBy(
                        () ->
                                SignInStartSteps.defaultProvider(
                                        AgentsAnswer.entry(agents, AgentsAnswer.STUB)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("agents[1].defaultProvider is null");
        assertThatThrownBy(() -> AgentsAnswer.entry(agents, "absent"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("has no entry whose name is absent");
    }

    @Test
    void aCallWaitsAsLongAsAWaitingStartMayTakeAndFailsOnAnErrorsAnswer() {
        assertThat(SignInStartSteps.call("TaskControl/Start", java.util.Map.of("task", "waiting")))
                .contains(" --max-time 600 ")
                .contains(" --fail-with-body");
    }
}
