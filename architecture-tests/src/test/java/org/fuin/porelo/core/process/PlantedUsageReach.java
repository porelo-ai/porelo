package org.fuin.porelo.core.process;

import org.fuin.porelo.core.UsageSums;

/**
 * A process class that takes the usage records of core's root package: CoreLayersTest must refuse
 * it.
 */
public final class PlantedUsageReach {

    private PlantedUsageReach() {}

    /**
     * Names the usage sums.
     *
     * @return Their class.
     */
    public static Class<?> sums() {
        return UsageSums.class;
    }
}
