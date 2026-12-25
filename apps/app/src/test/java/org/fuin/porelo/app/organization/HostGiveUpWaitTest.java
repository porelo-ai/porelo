package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;

import org.fuin.porelo.testing.StepLines;
import org.junit.jupiter.api.Test;

/** Tests that the central forge's token typed at a terminal is one wait that says how it ended. */
class HostGiveUpWaitTest {

    @Test
    void aTypedTokenIsOneWaitAndTheEndOfInputIsNoAnswer() {
        try (StepLines steps = new StepLines()) {
            assertThat(HostGiveUpCommand.typed(() -> "marker-token".toCharArray()))
                    .isEqualTo("marker-token".toCharArray());
            assertThat(HostGiveUpCommand.typed(() -> null)).isNull();

            assertThat(steps.lines())
                    .containsExactly(
                            "task=- wait-secret start",
                            "task=- wait-secret end result=ok",
                            "task=- wait-secret start",
                            "task=- wait-secret end result=canceled");
        }
    }
}
