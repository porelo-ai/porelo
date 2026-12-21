package org.fuin.porelo.runtime.recording;

import static org.assertj.core.api.Assertions.assertThat;

import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.container.TaskRestartsContract;
import org.junit.jupiter.api.Test;

/** Runs the {@link org.fuin.porelo.runtime.container.TaskRestarts} contract in memory. */
class RecordingRestartsTest extends TaskRestartsContract {

    private final RecordingRuntime runtime = new RecordingRuntime();

    @Override
    protected ContainerRuntime given() {
        final RecordingRuntime.Task task = new RecordingRuntime.Task(TASK, "a1b2c3");
        task.running = true;
        runtime.state().tasks.put(TASK, task);
        return runtime;
    }

    @Override
    protected void agentWrites(final String path, final String content) {
        runtime.state().tasks.get(TASK).files.put(path, content);
    }

    @Override
    protected boolean reached() {
        return runtime.state().asked.stream()
                .anyMatch(
                        line ->
                                runtime.state()
                                        .tasks
                                        .containsKey(line.substring(line.indexOf(' ') + 1)));
    }

    @Test
    void recordsEachCallByItsRoleAndTheContainerItNamed() {
        final ContainerRuntime machine = given();
        agentWrites("/workspace/notes.md", "marker\n");

        machine.restarts().orElseThrow().startAgain(TASK);
        machine.restarts().orElseThrow().copyOut(TASK, "/workspace/notes.md", directory);

        assertThat(runtime.state().asked)
                .containsExactly("restarts.startAgain " + TASK, "restarts.copyOut " + TASK);
    }
}
