package org.fuin.porelo.app.task;

import org.fuin.porelo.runtime.container.TaskPid;

/**
 * A task class that names a task's process itself, as only the runtime and the shield may; read
 * only by {@code TaskPidUsersTest}.
 */
public final class PlantedTaskPidUser {

    private PlantedTaskPidUser() {}

    /**
     * Reads a process as a helper's options name it.
     *
     * @param pid The process id.
     * @param started When it started.
     * @return The process, typed as nothing in particular.
     */
    public static Object reaches(final long pid, final String started) {
        return TaskPid.parse(pid, started);
    }
}
