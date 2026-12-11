package org.fuin.porelo.runtime.container;

import java.util.List;
import java.util.Optional;

/** A task container's processes, as the host sees them. */
public interface TaskProcesses {

    /**
     * Returns the host process id of a running container's init process.
     *
     * @param container Container name or id.
     * @return Process id, or empty if the container is not running.
     */
    Optional<Long> pidOf(String container);

    /**
     * Returns a running container's init process with the instant it started, the process id asked
     * of the runtime as {@link #pidOf} asks it, and never read from a file.
     *
     * @param container Container name or id.
     * @return The process, or empty if the container is not running or its process cannot be read.
     */
    default Optional<TaskPid> processOf(final String container) {
        return pidOf(container)
                .flatMap(
                        pid ->
                                ProcessHandle.of(pid)
                                        .flatMap(handle -> handle.info().startInstant())
                                        .map(started -> new TaskPid(pid, started)));
    }

    /**
     * Tells whether a process found by {@link #processOf} is still the one it was: alive, with the
     * start instant it had. A container that ended and a process id reused since both answer {@code
     * false}.
     *
     * @param process The process as it was found.
     * @return Whether it is still that process.
     */
    default boolean holds(final TaskPid process) {
        return ProcessHandle.of(process.pid())
                .filter(ProcessHandle::isAlive)
                .flatMap(handle -> handle.info().startInstant())
                .map(process.started()::equals)
                .orElse(false);
    }

    /**
     * Lists the processes running in a container, each by the words of its command line, as the
     * host's process table shows them.
     *
     * @param container Container name or id.
     * @return The words of each process, or empty when the runtime did not say.
     */
    Optional<List<List<String>>> processes(String container);

    /**
     * Returns how many paths the container has that its image does not.
     *
     * @param container Container name or id.
     * @return How many paths were added, or zero when the runtime cannot say.
     */
    long addedPaths(String container);
}
