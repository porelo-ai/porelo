package org.fuin.porelo.core.project;

import org.fuin.porelo.core.project.file.ProjectReader;

/** A project record that reaches into the file format: CoreLayersTest must refuse it. */
public final class PlantedFileFormatUse {

    private PlantedFileFormatUse() {}

    /**
     * Names a class of the file format.
     *
     * @return The file format's class.
     */
    public static Class<?> reader() {
        return ProjectReader.class;
    }
}
