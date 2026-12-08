package org.fuin.porelo.app.task;

import java.util.Map;

/**
 * The credentials a start names once the run's own are added to the project's.
 *
 * @param declaredOrAdded Each credential's name with what it is for, in the order named.
 */
record CredentialsNamed(Map<String, String> declaredOrAdded) {

    /** Keeps the names as given, in their order. */
    CredentialsNamed {
        declaredOrAdded = java.util.Collections.unmodifiableMap(declaredOrAdded);
    }
}
