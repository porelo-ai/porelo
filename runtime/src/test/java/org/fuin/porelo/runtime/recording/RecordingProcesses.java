package org.fuin.porelo.runtime.recording;

import java.util.List;
import java.util.Optional;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.runtime.container.TaskPid;
import org.fuin.porelo.runtime.container.TaskProcesses;

/** A task's processes, as a test sets them on the task. */
final class RecordingProcesses implements TaskProcesses {

    private final RecordingRuntime.State state;

    RecordingProcesses(final RecordingRuntime.State state) {
        this.state = state;
    }

    /** Reads the process a mark of {@link RecordingContainers} names, from the mark alone. */
    @Override
    public Optional<TaskPid> processOf(final RunMark mark) {
        state.ask("processOf " + mark);
        final String[] parts = mark.value().split("/", -1);
        if (parts.length != 4) {
            return Optional.empty();
        }
        try {
            return Optional.of(new TaskPid(Long.parseLong(parts[2]), Long.parseLong(parts[3])));
        } catch (final NumberFormatException ex) {
            return Optional.empty();
        }
    }

    @Override
    public boolean holds(final TaskPid process) {
        state.ask("holds " + process.pid());
        return state.tasks.values().stream()
                .anyMatch(
                        task ->
                                task.running
                                        && task.pid == process.pid()
                                        && task.started == process.started());
    }

    @Override
    public Optional<List<List<String>>> processes(final String container) {
        state.ask("processes " + container);
        return HeldTasks.find(state, container)
                .filter(task -> task.running)
                .map(task -> List.copyOf(task.processes));
    }

    @Override
    public Optional<Boolean> endedForMemory(final String container) {
        state.ask("endedForMemory " + container);
        return HeldTasks.find(state, container).map(task -> !task.running && task.endedForMemory);
    }

    @Override
    public java.util.OptionalLong addedPaths(final String container, final List<String> without) {
        state.ask("addedPaths " + container + (without.isEmpty() ? "" : " without " + without));
        if (state.refusing.containsKey("addedPaths")) {
            return java.util.OptionalLong.empty();
        }
        return java.util.OptionalLong.of(
                HeldTasks.find(state, container).map(task -> task.added).orElse(0L));
    }
}
