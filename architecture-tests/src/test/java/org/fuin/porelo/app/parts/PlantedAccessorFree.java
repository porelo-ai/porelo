package org.fuin.porelo.app.parts;

import org.fuin.porelo.app.base.PoreloContext;

/**
 * A class that reads only a narrow accessor of the context; read only by {@code
 * ContextAccessorCallersTest}.
 */
public final class PlantedAccessorFree {

    private PlantedAccessorFree() {}

    /**
     * Returns the machine's paths.
     *
     * @param machine The context.
     * @return The paths, typed as nothing in particular.
     */
    public static Object paths(final PoreloContext machine) {
        return machine.paths();
    }
}
