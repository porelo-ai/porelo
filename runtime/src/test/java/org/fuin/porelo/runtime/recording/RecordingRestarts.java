package org.fuin.porelo.runtime.recording;

import java.nio.file.Path;
import org.fuin.porelo.runtime.container.TaskRestarts;

/**
 * TaskRestarts in memory: a stopped task runs again as the same task, its id and files as they
 * were, and what a test asks is recorded in the runtime's state as {@code restarts.startAgain} and
 * {@code restarts.copyOut} with the container. A name the state holds no record of is refused, as
 * Podman refuses it.
 */
public final class RecordingRestarts implements TaskRestarts {

    private final RecordingRuntime.State state;

    RecordingRestarts(final RecordingRuntime.State state) {
        this.state = state;
    }

    @Override
    public void startAgain(final String container) {
        state.ask("restarts.startAgain " + container);
        final RecordingRuntime.Task task = HeldTasks.of(state, container);
        task.running = true;
        // Another run of the same container: a mark of the earlier one answers that it ended.
        task.run++;
    }

    @Override
    public void copyOut(final String container, final String source, final Path target) {
        state.ask("restarts.copyOut " + container);
        RecordingFiles.copy(state, container, source, target);
    }
}
