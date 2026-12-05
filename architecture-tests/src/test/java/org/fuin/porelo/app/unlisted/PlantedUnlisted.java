package org.fuin.porelo.app.unlisted;

/** A class in a package no layer names; read only by {@code AreaLayersTest}. */
public final class PlantedUnlisted {

    private PlantedUnlisted() {}

    /**
     * Names a class of the task area, which a class in no layer would reach unseen.
     *
     * @return The task area's class.
     */
    public static Class<?> taskClass() {
        return org.fuin.porelo.app.task.TaskAttachCommand.class;
    }
}
