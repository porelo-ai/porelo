package org.fuin.porelo.ecosystem.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class ContractTest {
    @Test
    void everyFunctionHasItsMethodsInThePublishedService() throws Exception {
        try (var input =
                EcosystemProtocol.class.getResourceAsStream(
                        EcosystemProtocol.INTERFACE + ".varlink")) {
            String idl =
                    new String(
                            Objects.requireNonNull(input).readAllBytes(), StandardCharsets.UTF_8);
            assertThat(
                            Pattern.compile("(?m)^method (\\w+)\\(")
                                    .matcher(idl)
                                    .results()
                                    .map(m -> m.group(1))
                                    .toList())
                    .as("implementers and callers use the same service methods")
                    .containsExactlyInAnyOrderElementsOf(
                            EcosystemContracts.BUILD_TOOL.functions().stream()
                                    .flatMap(f -> f.methods().stream())
                                    .toList());
            assertThat(idl)
                    .as("optional functions have a typed refusal")
                    .contains("error NotSupported (function: string)");
        }
        assertThat(EcosystemContracts.BUILD_TOOL.mandatory())
                .as("a plugin must detect and configure")
                .containsExactlyInAnyOrder("detect", "configure");
    }
}
