package org.fuin.porelo.runtime.container;

import java.util.List;
import java.util.Optional;

/** A task container's processes, as the host sees them. */
public interface TaskProcesses {

    /**
     * Returns the init process of the run a mark names, as the runtime read it when it gave the
     * mark: whether that run still goes on is {@link TaskContainers#ask}'s, asked right before the
     * process is used.
     *
     * @param mark A mark this runtime gave.
     * @return The process, or empty for a mark this runtime did not give.
     */
    Optional<TaskPid> processOf(RunMark mark);

    /**
     * Tells whether a process a starter named to a helper is still the one it was: alive, with the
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
     * @return How many paths were added, or empty when the runtime cannot say.
     */
    java.util.OptionalLong addedPaths(String container);
}
