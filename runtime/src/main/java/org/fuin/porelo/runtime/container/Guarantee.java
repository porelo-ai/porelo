package org.fuin.porelo.runtime.container;

/**
 * A promise a container runtime keeps for every task, which Porelo asks of it before a task starts.
 *
 * <p>Every value is required of every start and resume. A project may set its memory or processor
 * limit to none; the runtime must be able to keep one all the same, so what is required does not
 * depend on the project.
 */
public enum Guarantee {

    /**
     * The work of a task is kept over a stop of its container: the files it wrote, inside its
     * workspace and outside it, are there when it goes on. A stop at the end of a session or in a
     * panic is then never a loss.
     */
    KEEPS_WORK_OVER_STOP,

    /** Nothing in a task's container gains a privilege it did not start with. */
    NO_NEW_PRIVILEGES,

    /** A task's container holds no capability beyond the few Porelo adds back. */
    CAPABILITIES_DROPPED,

    /** A task's container has a network namespace of its own, where its firewall is loaded. */
    PRIVATE_NETWORK,

    /** The first process of a task's container reaps every process orphaned in it. */
    REAPING_INIT,

    /** A task's container is held to a memory limit. */
    MEMORY_LIMIT,

    /** A task's container is held to a processor limit. */
    PROCESSOR_LIMIT,

    /** A task's container is held to a limit on its number of processes. */
    PROCESS_LIMIT
}
