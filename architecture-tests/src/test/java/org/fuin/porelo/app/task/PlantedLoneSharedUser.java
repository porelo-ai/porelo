package org.fuin.porelo.app.task;

import org.fuin.porelo.app.base.PlantedLoneShared;

/** The one planted area class that uses the planted shared class. */
final class PlantedLoneSharedUser {

    private PlantedLoneSharedUser() {}

    static String value() {
        return PlantedLoneShared.VALUE;
    }
}
