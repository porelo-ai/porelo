package org.fuin.porelo.app.signing;

/**
 * A class of app-signing that uses the context of app-base, as no class of app-signing may; read
 * only by {@code AreaLayersTest}.
 */
public final class PlantedSigningBreach {

    private PlantedSigningBreach() {}

    /**
     * Names the context.
     *
     * @return The context's class.
     */
    public static Class<?> contextClass() {
        return org.fuin.porelo.app.base.PoreloContext.class;
    }
}
