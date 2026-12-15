package org.fuin.porelo.app.cli;

/**
 * A class of app-cli that uses the context of app-base, as no class of app-cli may; read only by
 * {@code AreaLayersTest}.
 */
public final class PlantedCliBreach {

    private PlantedCliBreach() {}

    /**
     * Names the context.
     *
     * @return The context's class.
     */
    public static Class<?> contextClass() {
        return org.fuin.porelo.app.base.PoreloContext.class;
    }
}
