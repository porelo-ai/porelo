package org.fuin.porelo.ecosystem.stub;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.fuin.porelo.ecosystem.api.Ecosystem;
import org.fuin.porelo.ecosystem.api.EcosystemContracts;
import org.fuin.porelo.wire.adapter.AdapterDescription.Service;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledInNativeImage;

/** A stub must not advertise a function that still uses the unsupported default. */
@DisabledInNativeImage
class DescribeContractTest {
    @Test
    void statedFunctionsMatchTheMethodsTheStubOverrides() {
        final StubEcosystem ecosystem = new StubEcosystem(Path.of("unused-answers.json"));
        assertThat(ecosystem.describe().service("build-tool").orElseThrow())
                .extracting(Service::version, Service::minor)
                .containsExactly(EcosystemContracts.BUILD_TOOL.version(), 0);
        final var overridden =
                java.util.Arrays.stream(StubEcosystem.class.getMethods())
                        .filter(method -> method.getDeclaringClass() != Ecosystem.class)
                        .map(java.lang.reflect.Method::getName)
                        .collect(java.util.stream.Collectors.toSet());
        assertThat(
                        ecosystem
                                .describe()
                                .checked(EcosystemContracts.KNOWN)
                                .service("build-tool")
                                .orElseThrow()
                                .functions())
                .as("the stub's promises match the methods it implements")
                .containsExactlyInAnyOrderElementsOf(
                        EcosystemContracts.BUILD_TOOL.functions().stream()
                                .map(function -> function.name())
                                .filter(name -> overridden.contains(camel(name)))
                                .toList());
    }

    /** The method that serves a function: {@code offered-secret} is {@code offeredSecret}. */
    private static String camel(final String function) {
        final StringBuilder method = new StringBuilder();
        boolean up = false;
        for (final char each : function.toCharArray()) {
            if (each == '-') {
                up = true;
            } else {
                method.append(up ? Character.toUpperCase(each) : each);
                up = false;
            }
        }
        return method.toString();
    }
}
