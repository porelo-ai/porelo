package org.fuin.porelo.wire;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class ChosenEnvironmentTest {

    @Test
    void theCollectorsAddressAndTheSwitchPassAndAHeaderWithAKeyDoesNot() {
        final Map<String, String> caller =
                Map.of(
                        "PATH", "/usr/bin",
                        "OTEL_EXPORTER_OTLP_ENDPOINT", "http://127.0.0.1:9",
                        "OTEL_SDK_DISABLED", "true",
                        "OTEL_EXPORTER_OTLP_HEADERS", "authorization=marker",
                        "OTEL_EXPORTER_OTLP_TRACES_HEADERS", "authorization=marker",
                        "TRACEPARENT", "00-1-1-01");

        assertThat(ChosenEnvironment.base(caller))
                .containsOnlyKeys(
                        "PATH", "LANG", "OTEL_EXPORTER_OTLP_ENDPOINT", "OTEL_SDK_DISABLED");
        assertThat(ChosenEnvironment.telemetry(caller))
                .containsOnlyKeys("OTEL_EXPORTER_OTLP_ENDPOINT", "OTEL_SDK_DISABLED");
        assertThat(ChosenEnvironment.telemetry(Map.of("OTEL_SDK_DISABLED", " ")))
                .as("a blank setting is none")
                .isEmpty();
    }
}
