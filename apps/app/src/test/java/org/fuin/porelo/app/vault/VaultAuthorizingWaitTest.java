package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.testing.StepLines;
import org.fuin.porelo.vault.oauth.DeviceGrant;
import org.fuin.porelo.vault.oauth.TokenPurchase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Tests the wait of a service's sign-in. Harm: the time a person takes at a browser is counted as
 * the service's, or a client that went away reads as a service that failed.
 */
class VaultAuthorizingWaitTest {

    private static final Duration TIME = Duration.ofMinutes(10);

    private final StepLines steps = new StepLines();

    @AfterEach
    void putBack() {
        steps.close();
    }

    private static DeviceGrant.Outcome outcome(final String state) {
        return new DeviceGrant.Outcome(state, null, null, null, "");
    }

    private List<String> ending(final String state) throws Exception {
        VaultAuthorizing.decided(TIME, () -> {}, () -> outcome(state));
        return steps.lines();
    }

    @Test
    void theWaitBeginsBeforeTheLinkIsShownAndARefusalIsAnAnswer() throws Exception {
        final List<String> atShowing = new ArrayList<>();

        VaultAuthorizing.decided(
                TIME, () -> atShowing.addAll(steps.lines()), () -> outcome("refused"));

        assertThat(atShowing).containsExactly("task=- wait-sign-in start");
        assertThat(steps.lines()).isEqualTo(StepLines.pair("-", "wait-sign-in", "ok"));
    }

    @Test
    void aGrantIsAnAnswer() throws Exception {
        assertThat(ending("granted")).isEqualTo(StepLines.pair("-", "wait-sign-in", "ok"));
    }

    @Test
    void aDecisionThatNeverCameIsCanceled() throws Exception {
        assertThat(ending("expired")).isEqualTo(StepLines.pair("-", "wait-sign-in", "canceled"));
    }

    @Test
    void aClientThatWentBeforeItWasShownTheLinkIsCanceledAndNobodyIsWaitedFor() {
        final IOException gone = new IOException("gone");

        assertThatThrownBy(
                        () ->
                                VaultAuthorizing.decided(
                                        TIME,
                                        () -> {
                                            throw gone;
                                        },
                                        () -> {
                                            throw new AssertionError("waited for");
                                        }))
                .isSameAs(gone);
        assertThat(steps.lines()).isEqualTo(StepLines.pair("-", "wait-sign-in", "canceled"));
    }

    @Test
    void anInterruptIsCanceledAndAServicesErrorFailed() {
        assertThatThrownBy(
                        () ->
                                VaultAuthorizing.decided(
                                        TIME,
                                        () -> {},
                                        () -> {
                                            throw new InterruptedException();
                                        }))
                .isInstanceOf(InterruptedException.class);
        assertThatThrownBy(
                        () ->
                                VaultAuthorizing.decided(
                                        TIME,
                                        () -> {},
                                        () -> {
                                            throw new TokenPurchase.Refused("marker-refusal");
                                        }))
                .isInstanceOf(TokenPurchase.Refused.class);

        assertThat(steps.lines())
                .containsExactly(
                        "task=- wait-sign-in start",
                        "task=- wait-sign-in end result=canceled",
                        "task=- wait-sign-in start",
                        "task=- wait-sign-in end result=failed");
    }

    @Test
    void withoutTimeToDecideNobodyIsWaitedFor() throws Exception {
        VaultAuthorizing.decided(Duration.ZERO, () -> {}, () -> outcome("expired"));

        assertThat(steps.lines()).isEmpty();
    }

    @Test
    void showingItThatBreaksIsAFailureAndNoClientThatWent() {
        final IllegalStateException broken = new IllegalStateException("marker");
        final Error error = new Error("marker");
        try {
            for (final Throwable thrown : List.of(broken, error)) {
                assertThatThrownBy(
                                () ->
                                        VaultAuthorizing.decided(
                                                TIME,
                                                () -> {
                                                    Thread.currentThread().interrupt();
                                                    if (thrown instanceof Error one) {
                                                        throw one;
                                                    }
                                                    throw broken;
                                                },
                                                () -> outcome("granted")))
                        .isSameAs(thrown);
            }
        } finally {
            Thread.interrupted();
        }

        assertThat(steps.lines())
                .filteredOn(line -> line.contains(" end "))
                .containsExactly(
                        "task=- wait-sign-in end result=failed",
                        "task=- wait-sign-in end result=failed");
    }
}
