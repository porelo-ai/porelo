package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Which names a person can be shown for a task. */
class ReadableNameTest {

    @Test
    void oneLineOfUpToAHundredCharactersIsTaken() {
        assertThat(ReadableName.refusal("Analysis · #728 · demo")).isNull();
        assertThat(ReadableName.refusal("\uD83D\uDE00".repeat(100)))
                .as("counted as characters, not as the units they are stored in")
                .isNull();
    }

    // Harm: one row of a list reads as two, the second forged by whoever named the first.
    @ParameterizedTest
    @ValueSource(strings = {"", "a\nb", "a\rb", "a\u001bb", "a\u0085b", "a\u2028b", "a\u2029b"})
    void anEmptyOneAndOneThatIsNoLineAreRefused(final String name) {
        assertThat(ReadableName.refusal(name)).isNotNull();
    }

    @Test
    void oneThatIsTooLongIsRefusedNeverCut() {
        assertThat(ReadableName.refusal("a".repeat(101))).contains("longer than 100");
    }
}
