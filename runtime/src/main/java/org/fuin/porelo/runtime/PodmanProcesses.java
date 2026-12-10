package org.fuin.porelo.runtime;

import java.util.List;
import java.util.Optional;

/**
 * Podman's own process ids of a task's container, for the callers that must enter its namespace.
 * Only Podman gives one; code that only asks whether a task runs asks {@code
 * TaskContainers.running} instead.
 */
public interface PodmanProcesses {

    /**
     * Returns the host process id of a running container's init process.
     *
     * @param container Container name or id.
     * @return Process id, or empty if the container is not running.
     */
    Optional<Long> pidOf(String container);

    /**
     * Lists the processes in a running container, each as its columns.
     *
     * @param container Container name or id.
     * @return The rows, or empty if it cannot be asked.
     */
    Optional<List<List<String>>> processes(String container);
}
