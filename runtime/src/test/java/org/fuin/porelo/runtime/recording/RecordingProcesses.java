package org.fuin.porelo.runtime.recording;

import java.util.List;
import java.util.Optional;
import org.fuin.porelo.runtime.container.TaskPid;
import org.fuin.porelo.runtime.container.TaskProcesses;

/** A task's processes, as a test sets them on the task. */
final class RecordingProcesses implements TaskProcesses {

    private final RecordingRuntime.State state;

    RecordingProcesses(final RecordingRuntime.State state) {
        this.state = state;
    }

    @Override
    public Optional<Long> pidOf(final String container) {
        state.ask("pidOf " + container);
        return HeldTasks.find(state, container).filter(task -> task.running).map(task -> task.pid);
    }

    @Override
    public Optional<TaskPid> processOf(final String container) {
        state.ask("processOf " + container);
        return HeldTasks.find(state, container)
                .filter(task -> task.running)
                .map(task -> new TaskPid(task.pid, task.started));
    }

    @Override
    public boolean holds(final TaskPid process) {
        state.ask("holds " + process.pid());
        return state.tasks.values().stream()
                .anyMatch(
                        task ->
                                task.running
                                        && task.pid == process.pid()
                                        && task.started.equals(process.started()));
    }

    @Override
    public Optional<List<List<String>>> processes(final String container) {
        state.ask("processes " + container);
        return HeldTasks.find(state, container)
                .filter(task -> task.running)
                .map(task -> List.copyOf(task.processes));
    }

    @Override
    public long addedPaths(final String container) {
        state.ask("addedPaths " + container);
        return HeldTasks.find(state, container).map(task -> task.added).orElse(0L);
    }
}
