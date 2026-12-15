package org.fuin.porelo.app.kernel;

/**
 * A kernel class that uses the context of app-base, as no kernel class may; read only by {@code
 * AreaLayersTest}.
 */
public final class PlantedKernelBreach {

    private PlantedKernelBreach() {}

    /**
     * Names the context.
     *
     * @return The context's class.
     */
    public static Class<?> contextClass() {
        return org.fuin.porelo.app.base.PoreloContext.class;
    }
}
