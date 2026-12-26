package org.fuin.porelo.runtime.recording;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.NotATaskException;

/**
 * Finds the container a call names in the recording runtime's state, by the rules the podman
 * runtime resolves a name by; every role looks a container up here and nowhere else.
 *
 * <p>A name shaped like a task is resolved through the record Porelo keeps for it: a task the state
 * holds no record of, or one Porelo did not {@link RecordingRuntime.Task#recorded record}, is not a
 * task, and is refused as podman refuses it. Any other name, a login container's among them, and
 * any id are passed through as podman passes them, and match a container by its name or its id.
 */
final class HeldTasks {

    private HeldTasks() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the container a name or an id names.
     *
     * @param state The runtime's state.
     * @param container A container's name or id.
     * @return The container.
     * @throws NotATaskException For a task name the state holds no recorded task for.
     * @throws ContainerException For any other name or id no container has, as podman fails for an
     *     unknown container.
     */
    static RecordingRuntime.Task of(final RecordingRuntime.State state, final String container) {
        return held(state, container)
                .orElseThrow(() -> new ContainerException("no such container " + container));
    }

    /**
     * Returns the container a name or an id names, or empty where {@link #of} refuses it, as
     * podman's questions answer for a container they cannot ask.
     *
     * @param state The runtime's state.
     * @param container A container's name or id.
     * @return The container, or empty.
     */
    static Optional<RecordingRuntime.Task> find(
            final RecordingRuntime.State state, final String container) {
        try {
            return held(state, container);
        } catch (final NotATaskException ex) {
            return Optional.empty();
        }
    }

    /**
     * Returns the container a name or an id names, refusing only a task name.
     *
     * @param state The runtime's state.
     * @param container A container's name or id.
     * @return The container, or empty for a name or an id no container has that is no task name.
     * @throws NotATaskException For a task name the state holds no recorded task for.
     */
    static Optional<RecordingRuntime.Task> held(
            final RecordingRuntime.State state, final String container) {
        if (ContainerName.isTask(container)) {
            final RecordingRuntime.Task task = state.tasks.get(container);
            if (task == null || !task.recorded) {
                throw new NotATaskException(container);
            }
            return Optional.of(task);
        }
        RecordingRuntime.Task named = state.tasks.get(container);
        if (named == null) {
            named = state.logins.get(container);
        }
        if (named != null) {
            return Optional.of(named);
        }
        return all(state).stream().filter(task -> task.id.equals(container)).findFirst();
    }

    /**
     * Returns every container the state holds: the tasks, then the login containers.
     *
     * @param state The runtime's state.
     * @return The containers.
     */
    static List<RecordingRuntime.Task> all(final RecordingRuntime.State state) {
        final List<RecordingRuntime.Task> all = new ArrayList<>(state.tasks.values());
        all.addAll(state.logins.values());
        return all;
    }
}
