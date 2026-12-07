package org.fuin.porelo.core.project;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The one rule for a trailer's key and value, which the project, the start and the gate share. */
class CommitTrailersTest {

    @Test
    void aTrailerThatWouldChangeWhatItSaysIsRefused() {
        for (final String value :
                List.of(
                        "",
                        " a",
                        "a ",
                        "a\nb",
                        "a\rb",
                        "a\u0000b",
                        "a\u007fb",
                        "a\u0085b",
                        "a\u009fb",
                        "a`b",
                        "\u00e4",
                        "a".repeat(201))) {
            assertThat(CommitTrailers.refusal("Customer", value))
                    .as("value %s", value)
                    .contains("printable ASCII");
        }
    }

    @Test
    void aKeyOfLettersDigitsAndHyphensNotLedByAHyphenIsTaken() {
        for (final String key :
                List.of("", "-Customer", "Cust omer", "Cust:omer", "a".repeat(65))) {
            assertThat(CommitTrailers.refusal(key, "x"))
                    .as("key %s", key)
                    .contains("no trailer name");
        }
        assertThat(CommitTrailers.refusal("Customer-1", "x")).isNull();
        assertThat(CommitTrailers.refusal("a".repeat(64), "x")).isNull();
    }

    @Test
    void aValueOfOneToTwoHundredPrintableCharactersWithASpaceInsideIsTaken() {
        assertThat(CommitTrailers.refusal("Customer", "a".repeat(200))).isNull();
        assertThat(CommitTrailers.refusal("Customer", "a b")).isNull();
        assertThat(CommitTrailers.refusal("Customer", "x")).isNull();
    }
}
