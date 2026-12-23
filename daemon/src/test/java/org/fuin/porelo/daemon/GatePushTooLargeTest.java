package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import org.fuin.porelo.contracts.daemon.gate.PushTooLarge;
import org.fuin.porelo.gate.GateException;
import org.junit.jupiter.api.Test;

/**
 * Work past what a review reads is a refusal a client tells apart from every other: it still waits,
 * and nothing about git or the forge is to be repaired.
 */
class GatePushTooLargeTest {

    private static final String COMMIT = "a".repeat(40);

    @Test
    void workPastTheLimitIsAnsweredWithItsNameItsCommitAndTheLimit() {
        final Throwable answered =
                catchThrowable(
                        () ->
                                GateMethods.withinLimit(
                                        () -> "t",
                                        () -> {
                                            throw new GateException.TooLargeToReview(COMMIT, 5);
                                        }));

        assertThat(answered)
                .isInstanceOfSatisfying(
                        PushTooLarge.class,
                        ex -> {
                            assertThat(ex.name()).isEqualTo("t");
                            assertThat(ex.commit()).isEqualTo(COMMIT);
                            assertThat(ex.limit()).isEqualTo(5);
                        });
    }
}
