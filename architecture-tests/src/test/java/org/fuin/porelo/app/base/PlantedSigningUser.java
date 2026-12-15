package org.fuin.porelo.app.base;

/**
 * A base class that uses app-signing, as no base class may; read only by {@code AreaLayersTest}.
 */
public final class PlantedSigningUser {

    private PlantedSigningUser() {}

    /**
     * Names the class it may not use.
     *
     * @return That class.
     */
    public static Class<?> used() {
        return org.fuin.porelo.app.signing.SignedBy.class;
    }
}
