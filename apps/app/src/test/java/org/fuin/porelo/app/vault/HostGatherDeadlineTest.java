package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import org.fuin.porelo.core.process.Command;
import org.junit.jupiter.api.Test;

class HostGatherDeadlineTest {
    private static final Duration BOUND = Duration.ofSeconds(5);

    @Test
    void disconnectedWindowStopsTheOwnedProcess() {
        // A disconnected caller must not leave an owned process running in the daemon indefinitely.
        try (var runner =
                new HostGatherRunner(
                        Duration.ofSeconds(2),
                        () -> false,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT)) {
            // This command ends only when the runner kills it.
            final var error =
                    assertTimeoutPreemptively(
                            BOUND,
                            () ->
                                    assertThrows(
                                            HostGatherRefusal.class,
                                            () ->
                                                    runner.run(
                                                            Command.of("/usr/bin/sleep", "3600")
                                                                    .withChosenEnvironment(
                                                                            java.util.Map.of()))));
            assertThat(error.kind()).isEqualTo(HostGatherRefusal.Kind.CANCELLED);
        }
    }

    @Test
    void deadlineStopsAProcessThatNeverAnswers() {
        // A silent remote endpoint must not hold a daemon connection and its credentials forever.
        try (var runner =
                new HostGatherRunner(
                        Duration.ofMillis(50),
                        () -> true,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT)) {
            // This command ends only when the runner kills it.
            final var error =
                    assertTimeoutPreemptively(
                            BOUND,
                            () ->
                                    assertThrows(
                                            HostGatherRefusal.class,
                                            () ->
                                                    runner.run(
                                                            Command.of("/usr/bin/sleep", "3600")
                                                                    .withChosenEnvironment(
                                                                            java.util.Map.of()))));
            assertThat(error.kind()).isNotEqualTo(HostGatherRefusal.Kind.CANCELLED);
        }
    }

    @Test
    void aCommandsOwnShorterLimitHolds() {
        // A check bounded by its caller must not wait for the whole transfer's longer limit.
        try (var runner =
                new HostGatherRunner(
                        Duration.ofSeconds(30),
                        () -> true,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT)) {
            final long started = System.nanoTime();
            assertThrows(
                    HostGatherRefusal.class,
                    () ->
                            runner.run(
                                    Command.of("/usr/bin/sleep", "5")
                                            .withChosenEnvironment(java.util.Map.of())
                                            .withTimeout(Duration.ofMillis(200))));
            assertThat(Duration.ofNanos(System.nanoTime() - started))
                    .as("ended at the command's limit, not the runner's")
                    .isLessThan(Duration.ofSeconds(4));
        }
    }

    @Test
    void theRunnersOwnShorterLimitBeatsALongerCommandLimit() {
        // A caller's longer limit must not stretch what the whole transfer allows.
        try (var runner =
                new HostGatherRunner(
                        Duration.ofMillis(300),
                        () -> true,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT)) {
            final long started = System.nanoTime();
            assertThrows(
                    HostGatherRefusal.class,
                    () ->
                            runner.run(
                                    Command.of("/usr/bin/sleep", "5")
                                            .withChosenEnvironment(java.util.Map.of())
                                            .withTimeout(Duration.ofSeconds(30))));
            assertThat(Duration.ofNanos(System.nanoTime() - started))
                    .isLessThan(Duration.ofSeconds(4));
        }
    }

    @Test
    void aLimitInsteadOverridesAShorterRunnerLimit() {
        // A command that names its own longer limit in place of the runner's may run that long.
        try (var runner =
                new HostGatherRunner(
                        Duration.ofMillis(200),
                        () -> true,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT)) {
            final var answer =
                    runner.run(
                            Command.of("/usr/bin/sleep", "0.8")
                                    .withChosenEnvironment(java.util.Map.of())
                                    .withLimitInstead(Duration.ofSeconds(20)));
            assertThat(answer.exitCode()).isZero();
        }
    }

    @Test
    void aTimeLimitIsReportedAsATimeLimit() {
        // The refusal must say time ran out, not that output was too large.
        try (var runner =
                new HostGatherRunner(
                        Duration.ofMillis(100),
                        () -> true,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT)) {
            final var error =
                    assertThrows(
                            HostGatherRefusal.class,
                            () ->
                                    runner.run(
                                            Command.of("/usr/bin/sleep", "5")
                                                    .withChosenEnvironment(java.util.Map.of())));
            assertThat(error.details()).containsEntry("reason", "timeout");
            assertThat(error.getMessage()).contains("time limit").doesNotContain("16 MiB");
        }
    }
}
