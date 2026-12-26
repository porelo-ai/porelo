package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringReader;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.agent.api.ProviderDefinitionReader;
import org.fuin.porelo.app.account.Offer;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link GrantEntry}: the entry {@code porelo vault authorize} makes for a provider a
 * person has not stored anything for yet, from the provider's grant and the client id of the agent
 * that signs in.
 */
class GrantEntryTest {

    private static final ProviderDefinition PROVIDER_A =
            ProviderDefinitionReader.read(
                    new StringReader(
                            """
            name: provider-a
            upstream: https://api.provider-a.example
            dialects:
              openai: ""
            grant:
              kind: oauth-device
              device_authorization_url: https://forge.example/login/device/code
              token_url: https://forge.example/login/oauth/access_token
              scopes: read:user
            """),
                    "provider-a.yaml");

    private static final ProviderDefinition OPENROUTER =
            ProviderDefinitionReader.read(
                    new StringReader(
                            """
            name: openrouter
            upstream: https://openrouter.ai
            dialects:
              openai: "/api/v1"
            """),
                    "openrouter.yaml");

    private static AgentDefinition agent(final String name, final String grants) {
        return AgentDefinitionReader.read(
                new StringReader(
                        """
                name: %s
                binary: %s
                git_identity:
                  name: X
                  email: x@example.com
                headless:
                  prompt_flag: "-p"
                %s"""
                                .formatted(name, name, grants)),
                name + ".yaml");
    }

    private static final String SIGNS_IN =
            """
            login:
              grants:
                provider-a:
                  hosts:
                    forge.example: Ov23-forge
                    "*": Ov23-enterprise
                  owner: another tool's app
            """;

    @Test
    void makesTheEntryFromTheProvidersGrantAndTheAgentsClientId() {
        final GrantEntry.Choice choice =
                GrantEntry.choose(PROVIDER_A, List.of(agent("agent-b", SIGNS_IN)), null);

        assertThat(choice.refusal()).isNull();
        assertThat(choice.agent()).isEqualTo("agent-b");
        assertThat(choice.entry().type()).isEqualTo("oauth-device");
        assertThat(choice.entry().settings())
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of(
                                "client_id", "Ov23-forge",
                                "device_authorization_url",
                                        "https://forge.example/login/device/code",
                                "token_url", "https://forge.example/login/oauth/access_token",
                                "scopes", "read:user",
                                "client_owner", "another tool's app"));
    }

    @Test
    void refusesAProviderThatIsGrantedNothing() {
        // A key is stored with 'vault put'; there is nothing to authorize.
        assertThat(
                        GrantEntry.choose(OPENROUTER, List.of(agent("agent-b", SIGNS_IN)), null)
                                .refusal())
                .contains("vault put");
    }

    @Test
    void refusesWhenNoInstalledAgentSignsInToIt() {
        assertThat(GrantEntry.choose(PROVIDER_A, List.of(agent("agent-a", "")), null).refusal())
                .contains("no installed agent")
                .contains("provider-a");
    }

    @Test
    void asksWhichAgentWhenSeveralSignInAndTakesTheOneNamed() {
        final List<AgentDefinition> two =
                List.of(agent("agent-b", SIGNS_IN), agent("pi", SIGNS_IN));

        assertThat(GrantEntry.choose(PROVIDER_A, two, null).refusal())
                .contains("--agent")
                .contains("agent-b")
                .contains("pi");
        assertThat(GrantEntry.choose(PROVIDER_A, two, "pi").agent()).isEqualTo("pi");
        assertThat(GrantEntry.choose(PROVIDER_A, two, "agent-a").refusal()).contains("agent-a");
    }

    @Test
    void atATerminalSeveralAgentsAreOfferedByNumberInsteadOfAskingForAgent() {
        final List<AgentDefinition> two =
                List.of(agent("agent-b", SIGNS_IN), agent("pi", SIGNS_IN));
        final java.io.StringWriter said = new java.io.StringWriter();

        assertThat(
                        GrantEntry.choose(
                                        PROVIDER_A,
                                        two,
                                        null,
                                        new Offer(
                                                question -> "2",
                                                false,
                                                false,
                                                new java.io.PrintWriter(said, true)))
                                .agent())
                .isEqualTo("pi");
        assertThat(said.toString()).contains("1  agent-b").contains("2  pi");
        assertThat(GrantEntry.choose(PROVIDER_A, two, null, Offer.NOBODY).refusal())
                .contains("--agent");
    }
}
