package org.fuin.porelo.app.task;

import java.util.Objects;

/**
 * What a start was asked to do, as its steps read it.
 *
 * @param request The request.
 */
record Requested(LaunchRequest request) {

    /** Refuses a missing request. */
    Requested {
        Objects.requireNonNull(request, "request");
    }
}
