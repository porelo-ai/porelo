package org.fuin.porelo.containers;

import java.io.IOException;

/**
 * The ports of a task that stand for ports of its containers, which have no network. What connects
 * to one is carried to the {@link ContainerServer} as the two halves {@link Half} describes, with
 * the container's full id and port as their target.
 */
public interface Forwards {

    /**
     * Opens a port on the task's localhost for a port of a container. The container is prepared,
     * and its program may not run yet.
     *
     * @param container The container's full id.
     * @param port The container's port.
     * @param wanted The task's port asked for, or 0 for a free one.
     * @return The task's port.
     * @throws IOException When it cannot be opened, as a port that is taken.
     */
    int open(String container, int port, int wanted) throws IOException;

    /**
     * Ends every port of a container; one that has none is no failure.
     *
     * @param container The container's full id.
     */
    void end(String container);
}
