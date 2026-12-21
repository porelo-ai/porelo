package org.fuin.porelo.runtime.container;

/**
 * A container runtime, by its roles: what Porelo's areas are handed instead of a runtime's own
 * class, so that none of them names one.
 */
public interface ContainerRuntime {

    /**
     * Returns the role that lists, makes, starts, stops and removes task containers.
     *
     * @return The containers.
     */
    TaskContainers containers();

    /**
     * Returns the role that starts a stopped task's container again and reads out of it, where this
     * runtime has it.
     *
     * @return The restarts, or empty when a stopped container of this runtime never starts again.
     */
    java.util.Optional<TaskRestarts> restarts();

    /**
     * Returns the role that runs commands in a task.
     *
     * @return The commands.
     */
    TaskCommands commands();

    /**
     * Returns the role that moves files into and out of a task.
     *
     * @return The files.
     */
    TaskFiles files();

    /**
     * Returns the role that opens, reads and types into a task's session.
     *
     * @return The sessions.
     */
    TaskSessions sessions();

    /**
     * Returns the role that builds, loads, lists and removes task images.
     *
     * @return The images.
     */
    TaskImages images();

    /**
     * Returns what the runtime is and what it gives.
     *
     * @return The facts.
     */
    RuntimeFacts facts();

    /**
     * Returns the role that tells a task's processes, as the host sees them.
     *
     * @return The processes.
     */
    TaskProcesses processes();

    /**
     * Returns what the runtime needs of this machine and tells about it.
     *
     * @return The host.
     */
    RuntimeHost host();

    /**
     * Returns the role that shows from inside a task that its network block holds.
     *
     * @return The network probe.
     */
    TaskNetwork network();
}
