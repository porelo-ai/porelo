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
