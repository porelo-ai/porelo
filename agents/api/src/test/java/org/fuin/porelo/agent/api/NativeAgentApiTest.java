package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * The agent API as an image uses it, built with its own metadata and nobody else's: an agent found
 * through ServiceLoader reads its definition, and a provider declaration is read from a module's
 * resources.
 */
class NativeAgentApiTest {

    @Test
    void anAgentFoundThroughServiceLoaderReadsItsDefinition() {
        final Agent agent = AgentRegistry.discover().require("native-probe");

        assertThat(agent.definition().name()).isEqualTo("native-probe");
        assertThat(agent).isInstanceOf(NativeProbeAgent.class);
    }

    @Test
    void aProviderDeclarationIsReadFromAModulesResources() {
        final ProviderDefinition provider =
                ProviderDefinitionReader.fromResource(
                        NativeAgentApiTest.class, "/providers/neutral-provider.yaml");

        assertThat(provider.name()).isEqualTo("test-provider");
    }
}
