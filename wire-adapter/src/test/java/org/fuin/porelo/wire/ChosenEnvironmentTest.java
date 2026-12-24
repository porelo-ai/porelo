package org.fuin.porelo.wire;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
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
                .containsOnlyKeys("PATH", "LANG", "OTEL_SDK_DISABLED");
        assertThat(ChosenEnvironment.telemetry(caller, settings -> URI.create("http://it")))
                .containsOnlyKeys("OTEL_EXPORTER_OTLP_ENDPOINT", "OTEL_SDK_DISABLED");
        assertThat(ChosenEnvironment.telemetry(Map.of("OTEL_SDK_DISABLED", " ")))
                .as("a blank setting is none")
                .isEmpty();
    }

    @Test
    void aProgramWithoutARuleHandsOnNoAddressAndSaysSoOnceWithoutIt() {
        final Map<String, String> caller =
                Map.of("OTEL_EXPORTER_OTLP_ENDPOINT", "https://user:marker-value@example.org");
        final ByteArrayOutputStream said = new ByteArrayOutputStream();
        final PrintStream before = System.err;
        ChosenEnvironment.SAID.set(false);
        System.setErr(new PrintStream(said, true, StandardCharsets.UTF_8));
        try {
            for (int start = 0; start < 2; start++) {
                assertThat(ChosenEnvironment.telemetry(caller))
                        .as("what a program without a rule hands on")
                        .containsExactly(Map.entry("OTEL_SDK_DISABLED", "true"));
            }
        } finally {
            System.setErr(before);
        }
        assertThat(said.toString(StandardCharsets.UTF_8).lines())
                .as("the lines said over two starts")
                .containsExactly(ChosenEnvironment.NO_RULE);
    }
}
