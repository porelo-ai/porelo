package org.fuin.porelo.runtime.container;

/**
 * A promise a container runtime keeps for every task, which Porelo asks of it before a task starts.
 */
public enum Guarantee {

    /**
     * The work of a task is kept over a stop of its container: the files it wrote, inside its
     * workspace and outside it, are there when it goes on. A stop at the end of a session or in a
     * panic is then never a loss.
     */
    KEEPS_WORK_OVER_STOP
}
