package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * Tests for how {@link WaitingSteps} reads {@code task status --json} and {@code task list --json}.
 */
class WaitingStepsTest {

    private static final JsonAnswer LIST = Recorded.parsed(Recorded.answer("task-list.json"));

    private static final JsonAnswer STATUS = Recorded.parsed(Recorded.answer("task-status.json"));

    @Test
    void aDeadRowOfAnotherProjectIsNotReadAsThisScenarios() {
        // Seen on a leg: one failed scenario's dead task stood above the next one's, and was read.
        assertThat(WaitingSteps.row(LIST, "rests", "attended"))
                .as("the row of the task's own project")
                .hasValueSatisfying(
                        row -> {
                            assertThat(row.text("project")).isEqualTo("rests");
                            assertThat(row.text("activity")).isEqualTo("AT_REST");
                        });
    }

    @Test
    void noRowOfThatProjectIsNoRow() {
        assertThat(WaitingSteps.row(LIST, "works", "attended")).as("not listed").isEmpty();
    }

    @Test
    void theListReaderFailsNamingAFieldItsRowsLost() {
        final JsonAnswer list = Recorded.parsed(Recorded.without("task-list.json", "project"));

        assertThatThrownBy(() -> WaitingSteps.row(list, "rests", "attended"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("has no tasks[0].project");
    }

    @Test
    void readsTheActivityAndTheScreenAsTheirEnumNames() {
        assertThat(WaitingSteps.activity(STATUS)).isEqualTo("AT_REST");
        assertThat(WaitingSteps.screen(STATUS)).isEqualTo(WaitingSteps.WAITING);
    }

    @Test
    void theStatusReaderFailsNamingAFieldTheAnswerLost() {
        final JsonAnswer status = Recorded.parsed(Recorded.without("task-status.json", "screen"));

        assertThatThrownBy(() -> WaitingSteps.screen(status))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("has no screen")
                .hasMessageContaining("screenWaitingFor");
    }

    @Test
    void anAbsentTaskFailsAsAbsentBeforeAnyField() {
        // task status --json answers a task that is not there with exit 0: without this, the
        // scenario would fail on 'no activity' and send its reader looking for a renamed field.
        final JsonAnswer absent = Recorded.parsed(Recorded.answer("task-status-absent.json"));

        assertThat(WaitingSteps.exists(absent)).isFalse();
        assertThatThrownBy(() -> WaitingSteps.activity(absent))
                .isInstanceOf(AssertionError.class)
                .hasMessageStartingWith("task absent: ")
                .hasMessageContaining("porelo-rests_attended")
                .hasMessageNotContaining("has no activity");
        assertThat(WaitingSteps.exists(STATUS)).isTrue();
    }
}
