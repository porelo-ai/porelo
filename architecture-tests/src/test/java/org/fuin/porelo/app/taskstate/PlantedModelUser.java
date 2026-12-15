package org.fuin.porelo.app.taskstate;

/**
 * A class of the task state that uses app-model, as none may; read only by {@code AreaLayersTest}.
 */
public final class PlantedModelUser {

    private PlantedModelUser() {}

    /**
     * Names the class it may not use.
     *
     * @return That class.
     */
    public static Class<?> used() {
        return org.fuin.porelo.app.model.TaskInventory.class;
    }
}
