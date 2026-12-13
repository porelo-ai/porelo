package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A Start without an agent is wrong use beside anything only an agent or a right uses, so the one
 * start that gets project services at another task's work never brings an agent or a right in.
 */
class NoAgentStartTest {

    private static Map<String, Object> start(final String name, final Object value) {
        final Map<String, Object> parameters = new HashMap<>();
        parameters.put("noAgent", true);
        parameters.put(name, value);
        return parameters;
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "agent",
                "provider",
                "credentialType",
                "prompt",
                "model",
                "effort",
                "subagents",
                "waitForSignIn"
            })
    void anythingOnlyAnAgentUsesIsRefused(final String name) {
        final Object value = "waitForSignIn".equals(name) ? (Object) Boolean.TRUE : "x";

        assertThat(StartCalls.noAgentRefused(start(name, value)))
                .as("noAgent beside %s", name)
                .startsWith("noAgent starts no agent and holds no right")
                .contains(name);
    }

    @Test
    void aRightAnEndWithTheAgentACredentialOrAnotherModeIsRefused() {
        assertThat(StartCalls.noAgentRefused(start("rights", List.of("push")))).contains("rights");
        assertThat(StartCalls.noAgentRefused(start("endWithAgent", true))).contains("endWithAgent");
        assertThat(StartCalls.noAgentRefused(start("credentials", Map.of("e", "https://f"))))
                .contains("credentials");
        assertThat(StartCalls.noAgentRefused(start("mode", "AGENT"))).contains("mode AGENT");
        assertThat(StartCalls.noAgentRefused(start("maxTurns", 3))).contains("maxTurns");
        assertThat(StartCalls.noAgentRefused(start("result", "out.txt"))).contains("result");
        assertThat(StartCalls.noAgentRefused(start("tokenHours", 2))).contains("tokenHours");
    }

    @Test
    void noRightsAShellAndNothingElseIsNoWrongUse() {
        final Map<String, Object> parameters = start("rights", List.of());
        parameters.put("mode", "SHELL");
        parameters.put("credentials", Map.of());

        assertThat(StartCalls.noAgentRefused(parameters)).isNull();
        assertThat(StartCalls.noAgentRefused(Map.of("agent", "some-agent")))
                .as("a start with an agent")
                .isNull();
        assertThat(StartCalls.noAgentRefused(Map.of("noAgent", "yes")))
                .isEqualTo("noAgent takes true or false");
    }
}
