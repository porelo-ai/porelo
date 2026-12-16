package org.fuin.porelo.core.project;

import java.lang.foreign.Arena;

/** A project record that reaches the Foreign Function API: CoreLayersTest must refuse it. */
public final class PlantedForeignUse {

    private PlantedForeignUse() {}

    /**
     * Names the foreign memory arena.
     *
     * @return The arena's class.
     */
    public static Class<?> arena() {
        return Arena.class;
    }
}
