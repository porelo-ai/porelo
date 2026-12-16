package org.fuin.porelo.core.project;

import org.fuin.porelo.wire.adapter.AdapterDescription;

/**
 * A project record that takes the adapter protocol's description: CoreLayersTest must refuse it.
 */
public final class PlantedProtocolUse {

    private PlantedProtocolUse() {}

    /**
     * Reads the adapter's name from its description.
     *
     * @param description What the adapter described of itself.
     * @return Its name.
     */
    public static String adapter(final AdapterDescription description) {
        return description.adapter();
    }
}
