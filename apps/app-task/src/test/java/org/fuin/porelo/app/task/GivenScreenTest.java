package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The screening of the files a start gives its task, with a stand-in for the message filter. */
class GivenScreenTest {

    private static Map<String, String> files() {
        final Map<String, String> files = new LinkedHashMap<>();
        files.put("a.txt", "fine");
        files.put("b.txt", "withhold me");
        files.put("c.txt", "never reached");
        return files;
    }

    @Test
    void everyFileTheFilterAcceptsLetsTheStartGoOn() {
        assertThat(GivenScreen.screen((peer, text) -> Optional.empty(), files())).isEmpty();
    }

    @Test
    void theFirstFileTheFilterWithholdsStopsTheStartNamingItAlone() {
        final java.util.List<String> asked = new java.util.ArrayList<>();

        final GivenScreen.Stopped stopped =
                GivenScreen.screen(
                                (peer, text) -> {
                                    asked.add(text);
                                    return text.startsWith("withhold")
                                            ? Optional.of("rule")
                                            : Optional.empty();
                                },
                                files())
                        .orElseThrow();

        assertThat(stopped.reason()).isEqualTo(StartRefusal.GIVEN_WITHHELD);
        assertThat(stopped.file()).isEqualTo("b.txt");
        assertThat(stopped.line())
                .contains("b.txt")
                .as("never what the file holds")
                .doesNotContain("withhold me")
                .doesNotContain("rule");
        assertThat(asked).as("nothing after the stop is asked").hasSize(2);
    }

    @Test
    void aFilterThatCannotRunStopsTheStartAsUnscreenedNeverAsAccepted() {
        final GivenScreen.Stopped stopped =
                GivenScreen.screen(
                                (peer, text) -> {
                                    throw new IOException("no filter");
                                },
                                files())
                        .orElseThrow();

        assertThat(stopped.reason()).isEqualTo(StartRefusal.GIVEN_UNSCREENED);
        assertThat(stopped.file()).isEqualTo("a.txt");
        assertThat(stopped.line()).doesNotContain("no filter");
    }

    @Test
    void aFileWithANulOrAByteOrderMarkIsUnscreenedWithoutAskingTheFilter() {
        for (final String text : java.util.List.of("a\0b", "\uFEFFtext")) {
            final GivenScreen.Stopped stopped =
                    GivenScreen.screen(
                                    (peer, each) -> {
                                        throw new AssertionError("asked");
                                    },
                                    Map.of("n.txt", text))
                            .orElseThrow();

            assertThat(stopped.reason()).isEqualTo(StartRefusal.GIVEN_UNSCREENED);
        }
    }
}
