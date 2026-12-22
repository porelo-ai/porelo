package org.fuin.porelo.wire;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.Test;

/** Tests for {@link WholeNumbers}: whole numbers read exactly, never cut. */
class WholeNumbersTest {

    @Test
    void aWholeNumberAsAPeerSendsItIsReadExactly() {
        assertThat(WholeNumbers.whole(Json.parseExact("12")))
                .as("a whole number arrives as a Long and is read as it is")
                .hasValue(12L);
        assertThat(WholeNumbers.wholeInt(Json.parseExact("-3"))).hasValue(-3);
        assertThat(WholeNumbers.whole(Json.parseExact("1.0")))
                .as("1.0 is the whole number 1 as the wire reads it")
                .hasValue(1L);
    }

    @Test
    void aFractionIsNoWholeNumberHoweverCloseItLies() {
        for (final String sent : new String[] {"1.5", "10.9", "1.00000000000000001", "-0.5"}) {
            assertThat(WholeNumbers.whole(Json.parseExact(sent)))
                    .as(sent + " is refused, never cut to a whole number")
                    .isEmpty();
        }
        assertThat(WholeNumbers.whole("3")).as("text is no number").isEmpty();
        assertThat(WholeNumbers.whole(null)).isEmpty();
    }

    @Test
    void aWholeNumberPastAnIntIsNoInt() {
        assertThat(WholeNumbers.wholeInt(1L << 32))
                .as("2^32 is refused, never read as 0 or held at the bound")
                .isEmpty();
        assertThat(WholeNumbers.wholeInt((long) Integer.MAX_VALUE)).hasValue(Integer.MAX_VALUE);
    }

    @Test
    void aFieldRecordedAsAFractionIsRefusedUnderItsNameAndOneAbsentKeepsItsDefault() {
        assertThat(WholeNumbers.wholeIntOr(null, "port", 7))
                .as("absent is the default")
                .isEqualTo(7);
        assertThat(WholeNumbers.wholeIntOr(443L, "port", 7)).isEqualTo(443);
        assertThatThrownBy(() -> WholeNumbers.wholeIntOr(1.5, "port", 7))
                .as("present and no whole number is never the default")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("port")
                .hasMessageContaining("1.5");
        assertThatThrownBy(() -> WholeNumbers.wholeIntOr("80", "port", 7))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("port");
        assertThatThrownBy(() -> WholeNumbers.wholeIntOr(1L << 32, "port", 7))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
