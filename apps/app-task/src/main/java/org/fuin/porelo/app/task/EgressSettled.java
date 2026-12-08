package org.fuin.porelo.app.task;

import java.util.Map;
import java.util.Objects;

/**
 * What settling what the project lets the task reach came to.
 *
 * @param projectOrigins Where each thing the project lets the task reach comes from, by name.
 */
record EgressSettled(Map<String, String> projectOrigins) {

    /** Refuses a missing part. */
    EgressSettled {
        Objects.requireNonNull(projectOrigins, "projectOrigins");
    }
}
