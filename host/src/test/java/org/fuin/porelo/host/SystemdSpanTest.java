package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** A stop timeout read wrong gives up on a person's manager too early, or waits without end. */
class SystemdSpanTest {

    @ParameterizedTest
    @CsvSource({
        "1min 30s, PT1M30S",
        "90s, PT1M30S",
        "2min, PT2M",
        "1h, PT1H",
        "500ms, PT0.5S",
        "1min 30.5s, PT1M30.5S",
        "1min 30s 500ms, PT1M30.5S",
        "250us, PT0.00025S",
        "1d 2h, PT26H",
        "1w, PT168H",
        "1month, PT730H30M",
        "1y, PT8766H",
        "90000000, PT1M30S",
        "0, PT0S"
    })
    void readsWhatSystemdPrints(String text, Duration span) {
        assertThat(SystemdSpan.parse(text + "\n")).isEqualTo(span);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "\n",
                "infinity",
                "soon",
                "s",
                "-5s",
                "1min soon",
                "1min 30",
                "90S",
                "1.s",
                "1fortnight",
                "9999999999999999999y",
                "2y",
                "292y"
            })
    void anythingElseNamesNoLength(String text) {
        assertThat(SystemdSpan.parse(text)).isNull();
    }
}
