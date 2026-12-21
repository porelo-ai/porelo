package org.fuin.porelo.app.task;

import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.runtime.container.TaskProcesses;

/**
 * A task class that reaches a task's process only through a generic return type, never naming it;
 * read only by {@code TaskPidUsersTest}.
 */
public final class PlantedGenericTaskPidUser {

    private PlantedGenericTaskPidUser() {}

    /**
     * Asks whether a run has a process, as a caller outside the runtime and the shield must not.
     *
     * @param processes The task's processes.
     * @param mark The run.
     * @return Whether it has one.
     */
    public static boolean runs(final TaskProcesses processes, final RunMark mark) {
        return processes.processOf(mark).isPresent();
    }
}
