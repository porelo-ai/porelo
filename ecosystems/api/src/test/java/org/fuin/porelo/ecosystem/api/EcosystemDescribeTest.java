package org.fuin.porelo.ecosystem.api;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.Test;

/** A missing mandatory function must not reach configuration of a task. */
class EcosystemDescribeTest {
    @Test
    void refusesAProgramWithoutConfigureByName() {
        final AdapterDescription description =
                AdapterDescription.of(
                        "example",
                        List.of(),
                        AdapterDescription.Service.of(
                                EcosystemContracts.BUILD_TOOL,
                                List.of("basic", "header"),
                                "detect"));
        assertThatThrownBy(
                        () ->
                                InstalledEcosystem.checked(
                                        Path.of("/program/example"),
                                        description,
                                        EcosystemContracts.KNOWN))
                .as("a plugin unable to configure repositories must be refused at describe")
                .isInstanceOf(EcosystemException.class)
                .hasMessageContaining("example")
                .hasMessageContaining("lacks the function configure");
    }
}
