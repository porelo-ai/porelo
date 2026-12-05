package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A run a shutdown ended must not be recorded as failed by whoever still waited on it, and one that
 * failed on a machine that stays up must.
 */
class MachineBootTest {

    @TempDir Path state;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    @Test
    void whileTheMachineGoesDownNoExitCodeIsARunsEnd() {
        runner.answering("systemctl is-system-running", "stopping\n");

        assertThat(MachineBoot.endedByShutdown(runner, state, 0, 0)).as("code 0").isTrue();
        assertThat(MachineBoot.endedByShutdown(runner, state, 143, 143)).as("code 143").isTrue();
    }

    @Test
    void whileThisAccountsManagerGoesDownNoExitCodeIsARunsEnd() {
        runner.answering("systemctl is-system-running", "running\n");
        runner.answering("systemctl --user is-system-running", "stopping\n");

        assertThat(MachineBoot.endedByShutdown(runner, state, 143, 143)).isTrue();
    }

    @Test
    void onAMachineThatStaysUpEveryExitCodeIsARunsEnd() {
        // A degraded machine answers with a failure and still stays up.
        runner.failing("systemctl is-system-running", 1, "degraded\n", "");

        assertThat(MachineBoot.endedByShutdown(runner, state, 143, null))
                .as("a client somebody killed")
                .isFalse();
        assertThat(MachineBoot.endedByShutdown(runner, state, 1, 1)).isFalse();
    }

    @Test
    void whereTheMachineCannotBeAskedOnlyAClientASignalEndedIsLeft() {
        runner.missing("systemctl");

        assertThat(MachineBoot.endedByShutdown(runner, state, 143, null))
                .as("it kept no code, so it was ended itself")
                .isTrue();
        assertThat(MachineBoot.endedByShutdown(runner, state, 143, 143))
                .as("it kept the code its agent ended with")
                .isFalse();
        assertThat(MachineBoot.endedByShutdown(runner, state, 1, null)).isFalse();
        assertThat(MachineBoot.endedByShutdown(runner, state.resolve("gone"), 143, null))
                .as("its task was removed, and nothing could be kept")
                .isFalse();
    }
}
