package org.fuin.porelo.app.parts;

/** A class with no seam field; read only by {@code SeamFieldsTest}. */
public final class PlantedSeamFree {

    /** A final field. */
    final Runnable fixed = () -> {};
}
