package org.fuin.porelo.runtime.container;

import java.nio.file.Path;

/**
 * Starting a task's stopped container again, and reading out of it while it is stopped: a role a
 * runtime may lack, as one whose ended container never starts again does. A task's first start is
 * {@link TaskContainers#start(String)}.
 */
public interface TaskRestarts {

    /**
     * Starts a stopped container again as the same container: its id and every file in it, inside
     * its workspace and outside it, are the ones it stopped with. A runtime that refuses or cannot
     * be run throws {@link org.fuin.porelo.core.process.CommandException}; a task name Porelo has
     * no record of is acted on by nothing and throws {@link
     * org.fuin.porelo.runtime.ContainerException}.
     *
     * @param container Container name.
     */
    void startAgain(String container);

    /**
     * Copies a file or directory out of a stopped container. A runtime that refuses or cannot be
     * run throws {@link org.fuin.porelo.core.process.CommandException}; a task name Porelo has no
     * record of is acted on by nothing and throws {@link
     * org.fuin.porelo.runtime.ContainerException}.
     *
     * @param container Container name.
     * @param source Path in the container.
     * @param target Path on the host.
     */
    void copyOut(String container, String source, Path target);
}
