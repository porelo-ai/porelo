package org.fuin.porelo.app.base;

/**
 * A base class that uses the task area, as no base class may; read only by {@code AreaLayersTest}.
 */
public final class PlantedLayerBreach {

    private PlantedLayerBreach() {}

    /**
     * Names a class of the task area.
     *
     * @return The task area's class.
     */
    public static Class<?> taskClass() {
        return org.fuin.porelo.app.task.TaskAttachCommand.class;
    }
}
