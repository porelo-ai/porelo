package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * Tests the time limit every command the kit runs on a machine is given, with a local shell
 * standing in for the machine's.
 */
class MachineLimitTest {

    @Test
    void aCommandThatHangsIsStoppedOnTheMachineAtItsLimit() {

        // A remote command had no limit: one hung 'podman exec' waited for the job's limit, and the
        // job lost every report of the scenarios that had already run.
        final String limited = Machine.limited("sleep 60", Duration.ofSeconds(1));

        final int exit =
                assertTimeoutPreemptively(
                        Duration.ofSeconds(20),
                        () -> {
                            final Process shell =
                                    new ProcessBuilder("sh", "-c", limited)
                                            .redirectErrorStream(true)
                                            .start();
                            return shell.waitFor();
                        });

        assertThat(exit).isEqualTo(124);
    }

    @Test
    void aCommandThatTimeoutStoppedOrKilledIsFollowedByTheSweep() {
        // 124: 'timeout' stopped the command; 137: it had to kill it after the grace.
        assertThat(Machine.stoppedAtALimit(124)).as("stopped by timeout").isTrue();
        assertThat(Machine.stoppedAtALimit(137)).as("killed by timeout after the grace").isTrue();
    }

    @Test
    void aCommandThatEndedOfItselfIsNotFollowedByTheSweep() {
        assertThat(Machine.stoppedAtALimit(0)).as("a command that succeeded").isFalse();
        assertThat(Machine.stoppedAtALimit(1)).as("a command that failed").isFalse();
        assertThat(Machine.stoppedAtALimit(143))
                .as("a command ended by a SIGTERM of its own")
                .isFalse();
    }

    @Test
    void theLimitIsLongerThanAnyScenarioStepTakes() {
        assertThat(Machine.COMMAND_LIMIT).isGreaterThanOrEqualTo(Duration.ofMinutes(20));
        assertThat(Machine.limited("true", Machine.COMMAND_LIMIT)).startsWith("timeout -k 10 ");
    }
}
