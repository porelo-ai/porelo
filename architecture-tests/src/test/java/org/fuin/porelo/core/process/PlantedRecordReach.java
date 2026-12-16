package org.fuin.porelo.core.process;

import org.fuin.porelo.core.project.Project;

/** A process class that takes a project record: CoreLayersTest must refuse it. */
public final class PlantedRecordReach {

    private PlantedRecordReach() {}

    /**
     * Names the project record.
     *
     * @return The record's class.
     */
    public static Class<?> record() {
        return Project.class;
    }
}
