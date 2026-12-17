package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.fuin.porelo.wire.adapter.ContractMethods;
import org.junit.jupiter.api.Test;

/**
 * Holds {@link AgentContracts#AGENT}'s table of functions and methods to the committed {@code
 * .varlink} file.
 */
class AgentContractsFileTest {

    @Test
    void theContractsMethodsAreExactlyTheMethodsItsFileDeclares() throws IOException {
        final String file = AgentContracts.AGENT.varlinkInterface() + ".varlink";
        try (InputStream in = AgentContracts.class.getResourceAsStream(file)) {
            assertThat(in).as(file).isNotNull();
            final String idl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(ContractMethods.differences(AgentContracts.AGENT, idl)).isEmpty();
        }
    }
}
