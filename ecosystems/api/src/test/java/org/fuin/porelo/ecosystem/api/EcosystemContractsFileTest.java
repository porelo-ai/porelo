package org.fuin.porelo.ecosystem.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.fuin.porelo.wire.adapter.ContractMethods;
import org.junit.jupiter.api.Test;

/**
 * Holds {@link EcosystemContracts#BUILD_TOOL}'s table of functions and methods to the committed
 * {@code .varlink} file.
 */
class EcosystemContractsFileTest {

    @Test
    void theContractsMethodsAreExactlyTheMethodsItsFileDeclares() throws IOException {
        final String file = EcosystemContracts.BUILD_TOOL.varlinkInterface() + ".varlink";
        try (InputStream in = EcosystemContracts.class.getResourceAsStream(file)) {
            assertThat(in).as(file).isNotNull();
            final String idl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(ContractMethods.differences(EcosystemContracts.BUILD_TOOL, idl)).isEmpty();
        }
    }
}
