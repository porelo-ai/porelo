package org.fuin.porelo.wire.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class AdapterTelemetryTest {

    private final List<String> happened = new ArrayList<>();

    private final AdapterTelemetry<String> telemetry =
            new AdapterTelemetry<>(
                    "off",
                    () -> "open",
                    (opened, routes) -> routes,
                    opened -> happened.add("ended " + opened));

    @Test
    void theTelemetryEndsOnceAndOnlyAfterTheServerIsClosed() {
        telemetry.serving("open", () -> happened.add("closed"), () -> happened.add("served"));

        assertThat(happened).containsExactly("served", "closed", "ended open");
    }

    @Test
    void aServerThatFailsStillEndsItsTelemetry() {
        assertThatThrownBy(
                        () ->
                                telemetry.serving(
                                        "open",
                                        () -> happened.add("closed"),
                                        () -> {
                                            throw new IllegalStateException("broke");
                                        }))
                .hasMessage("broke");
        assertThat(happened).containsExactly("closed", "ended open");
    }
}
