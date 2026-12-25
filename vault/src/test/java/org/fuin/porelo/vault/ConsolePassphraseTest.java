package org.fuin.porelo.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOError;
import java.io.IOException;
import java.util.Optional;
import org.fuin.porelo.testing.StepLines;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Tests the reading of {@link ConsolePassphrase}. Harm: a passphrase asked for twice, with stars
 * and then without, reads as two waits, or as an answer that never came.
 */
class ConsolePassphraseTest {

    private final StepLines steps = new StepLines();

    @AfterEach
    void putBack() {
        steps.close();
    }

    @Test
    void aPassphraseTypedWithStarsIsOneWait() {
        assertThat(
                        ConsolePassphrase.asked(
                                () -> Optional.of("marker".toCharArray()),
                                () -> {
                                    throw new AssertionError("asked a second time");
                                }))
                .get()
                .isEqualTo("marker".toCharArray());

        assertThat(steps.lines()).isEqualTo(StepLines.pair("-", "wait-passphrase", "ok"));
    }

    @Test
    void theReadWithoutStarsBelongsToTheSameWaitAndSaysHowItEnded() {
        assertThat(ConsolePassphrase.asked(Optional::empty, () -> "marker".toCharArray()))
                .isPresent();
        assertThat(ConsolePassphrase.asked(Optional::empty, () -> new char[0]))
                .as("Enter alone is an answer, and no passphrase")
                .isEmpty();
        assertThat(ConsolePassphrase.asked(Optional::empty, () -> null))
                .as("the end of input")
                .isEmpty();
        assertThatThrownBy(
                        () ->
                                ConsolePassphrase.asked(
                                        Optional::empty,
                                        () -> {
                                            throw new IOError(new IOException("gone"));
                                        }))
                .isInstanceOf(IOError.class);

        assertThat(steps.lines())
                .containsExactly(
                        "task=- wait-passphrase start",
                        "task=- wait-passphrase end result=ok",
                        "task=- wait-passphrase start",
                        "task=- wait-passphrase end result=ok",
                        "task=- wait-passphrase start",
                        "task=- wait-passphrase end result=canceled",
                        "task=- wait-passphrase start",
                        "task=- wait-passphrase end result=failed");
    }
}
