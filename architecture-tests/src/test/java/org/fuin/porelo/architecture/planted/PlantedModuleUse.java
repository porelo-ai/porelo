package org.fuin.porelo.architecture.planted;

import org.fuin.porelo.vault.VaultEntry;

/** A vault edge judged as core's bytecode, outside every real module's package. */
public final class PlantedModuleUse {

    private PlantedModuleUse() {}

    /** The dependency must survive compilation instead of being an inlined constant. */
    public static Class<?> used() {
        return VaultEntry.class;
    }
}
