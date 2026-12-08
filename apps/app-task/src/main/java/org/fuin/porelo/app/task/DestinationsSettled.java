package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.Destination;

/**
 * Where the credentials a start names go, as far as the task is given them.
 *
 * @param extras Each credential's name with its destination; none for a reviewer.
 */
record DestinationsSettled(Map<String, Destination> extras) {

    /** Keeps the destinations as given, in their order. */
    DestinationsSettled {
        extras = java.util.Collections.unmodifiableMap(extras);
    }
}
