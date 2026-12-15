package org.fuin.porelo.app.base;

/**
 * A base class that uses the task state, as no base class may; read only by {@code AreaLayersTest}.
 */
public final class PlantedTaskStateUser {

    private PlantedTaskStateUser() {}

    /**
     * Names the class it may not use.
     *
     * @return That class.
     */
    public static Class<?> used() {
        return org.fuin.porelo.app.taskstate.TaskRunner.class;
    }
}
