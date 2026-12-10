package org.fuin.porelo.runtime.recording;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.NotATaskException;
import org.junit.jupiter.api.Test;

/**
 * Pins that the recording runtime resolves a container as the podman runtime does: a task name only
 * through the task Porelo recorded, any other name or id passed through, and an unknown one refused
 * as podman fails for it.
 */
class HeldTasksTest {

    private static final String TASK = "porelo-p-real";

    private static final String UNRECORDED = "porelo-p-fake";

    private static final String LOGIN = "porelo-login-1700000000000";

    private static final String FOREIGN = "postgres";

    private final RecordingRuntime.State state = state();

    private static RecordingRuntime.State state() {
        final RecordingRuntime.State state = new RecordingRuntime().state();
        state.tasks.put(TASK, new RecordingRuntime.Task(TASK, "a1b2c3"));
        final RecordingRuntime.Task unrecorded = new RecordingRuntime.Task(UNRECORDED, "ffff00");
        unrecorded.recorded = false;
        state.tasks.put(UNRECORDED, unrecorded);
        state.tasks.put(FOREIGN, new RecordingRuntime.Task(FOREIGN, "0a0b0c"));
        state.logins.put(LOGIN, new RecordingRuntime.Task(LOGIN, "b0b0b0"));
        return state;
    }

    @Test
    void findsARecordedTaskByItsNameAndByItsId() {
        assertThat(HeldTasks.of(state, TASK).id).isEqualTo("a1b2c3");
        assertThat(HeldTasks.of(state, "a1b2c3").name).isEqualTo(TASK);
        assertThat(HeldTasks.find(state, TASK)).isPresent();
    }

    @Test
    void aTaskNameWithoutARecordedTaskIsNotATask() {
        assertThatThrownBy(() -> HeldTasks.of(state, UNRECORDED))
                .as("a task Porelo did not record")
                .isInstanceOf(NotATaskException.class)
                .hasMessageContaining(UNRECORDED);
        assertThatThrownBy(() -> HeldTasks.of(state, "porelo-p-gone"))
                .as("a task name no container has")
                .isInstanceOf(NotATaskException.class);
        assertThat(HeldTasks.find(state, UNRECORDED)).isEmpty();
        assertThat(HeldTasks.find(state, "porelo-p-gone")).isEmpty();
    }

    @Test
    void anotherNameOrAnIdIsPassedThroughAsPodmanPassesIt() {
        assertThat(HeldTasks.of(state, LOGIN).id).as("a login container").isEqualTo("b0b0b0");
        assertThat(HeldTasks.of(state, "b0b0b0").name).as("its id").isEqualTo(LOGIN);
        assertThat(HeldTasks.of(state, FOREIGN).id).as("a foreign container").isEqualTo("0a0b0c");
        assertThat(HeldTasks.of(state, "ffff00").name)
                .as("the id of a container named like a task, which podman passes through")
                .isEqualTo(UNRECORDED);
    }

    @Test
    void anotherNameOrAnIdNoContainerHasIsAnUnknownContainer() {
        for (final String unknown : new String[] {"redis", "999999", "porelo-login-1"}) {
            assertThatThrownBy(() -> HeldTasks.of(state, unknown))
                    .as(unknown)
                    .isExactlyInstanceOf(ContainerException.class)
                    .hasMessageContaining(unknown);
            assertThat(HeldTasks.find(state, unknown)).as(unknown).isEmpty();
        }
    }
}
