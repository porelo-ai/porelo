package org.fuin.porelo.ecosystem.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.fuin.porelo.contracts.base.Function;
import org.junit.jupiter.api.Test;

class ContractTest {

    @Test
    void aPluginMustDetectAndConfigureAndMayDoTheRest() {
        assertThat(EcosystemContracts.BUILD_TOOL.functions())
                .filteredOn(Function::mandatory)
                .extracting(Function::name)
                .containsExactlyInAnyOrder("detect", "configure");
    }
}
