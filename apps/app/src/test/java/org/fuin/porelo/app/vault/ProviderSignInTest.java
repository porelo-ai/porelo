package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringReader;
import java.util.List;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.agent.api.ProviderDefinitionReader;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Tests that a refusal names a sign-in that works for the provider: a wrong one sends a person to a
 * command that refuses, or stores a credential the task then does not find.
 */
class ProviderSignInTest {

    private static final ProviderDefinition GRANTED = provider("granted", true);

    private static final ProviderDefinition PLAIN = provider("plain", false);

    private static final String GRANTS =
            """
            login:
              grants:
                granted:
                  hosts:
                    "*": some-client
            """;

    private static ProviderDefinition provider(final String name, final boolean grant) {
        return ProviderDefinitionReader.read(
                new StringReader(
                        "name: "
                                + name
                                + "\nupstream: https://"
                                + name
                                + ".example\ndialects:\n  spoken: \"\"\n"
                                + (grant
                                        ? """
                                        grant:
                                          kind: oauth-device
                                          device_authorization_url: https://forge.example/device
                                          token_url: https://forge.example/token
                                        """
                                        : "")),
                name + ".yaml");
    }

    private static AgentDefinition agent(final String name, final String more) {
        return AgentDefinitionReader.read(
                new StringReader(
                        """
                        name: %s
                        binary: %s
                        git_identity: { name: X, email: x@example.com }
                        headless: { prompt_flag: "-p" }
                        provider:
                          dialect: spoken
                          default: %s
                          endpoint: url
                          base_url_env: X_BASE_URL
                        %s"""
                                .formatted(
                                        name,
                                        name,
                                        name.startsWith("other") ? "elsewhere" : "plain",
                                        more)),
                name + ".yaml");
    }

    private static List<String> way(
            final @Nullable ProviderDefinition provider,
            final AgentDefinition agent,
            final List<AgentDefinition> installed,
            final String... signingIn) {
        return ProviderSignIn.of(
                        provider,
                        agent,
                        () -> installed,
                        definition -> List.of(signingIn).contains(definition.name()))
                .command();
    }

    @Test
    void aGrantIsAuthorizedAndAnAgentNamedOnlyWhereSeveralGrantIt() {
        final AgentDefinition plain = agent("agent-a", "");
        final AgentDefinition first = agent("agent-b", GRANTS);
        final AgentDefinition second = agent("agent-c", GRANTS);

        assertThat(way(GRANTED, plain, List.of(plain, first), "agent-a"))
                .as("the agent's own login gives another credential")
                .containsExactly("vault", "authorize", "granted");
        assertThat(way(GRANTED, second, List.of(plain, first, second)))
                .containsExactly("vault", "authorize", "granted", "--agent", "agent-c");
        assertThat(way(GRANTED, plain, List.of(plain, first, second)))
                .containsExactly("vault", "authorize", "granted", "--agent", "agent-b");
        assertThat(way(GRANTED, plain, List.of(plain), "agent-a"))
                .as("nobody grants it, so the command would refuse")
                .isEmpty();
    }

    @Test
    void theAgentsOwnSignInComesBeforeAnotherAgentsForThatProvider() {
        final AgentDefinition asking = agent("agent-b", "");
        final AgentDefinition other = agent("agent-a", "");
        final AgentDefinition elsewhere = agent("other", "");
        final List<AgentDefinition> installed = List.of(other, asking, elsewhere);

        assertThat(way(PLAIN, asking, installed, "agent-a", "agent-b"))
                .containsExactly("vault", "login", "agent-b");
        assertThat(way(PLAIN, asking, installed, "agent-a", "other"))
                .containsExactly("vault", "login", "agent-a");
        assertThat(way(PLAIN, asking, installed, "other"))
                .as("an agent signing in to another provider is no way")
                .isEmpty();
        assertThat(way(PLAIN, elsewhere, installed, "agent-a", "other"))
                .as("the asking agent's own login stores another provider's credential")
                .containsExactly("vault", "login", "agent-a");
        assertThat(way(null, asking, installed, "agent-a"))
                .as("an agent that is not brokered is signed in by itself alone")
                .isEmpty();
    }
}
