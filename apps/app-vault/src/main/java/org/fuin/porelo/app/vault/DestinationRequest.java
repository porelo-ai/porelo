package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code Destination} or {@code RemoveDestination} asks.
 *
 * @param name The destination.
 */
public record DestinationRequest(String name) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static DestinationRequest from(final Map<String, Object> fields) {
        return new DestinationRequest(RequestFields.text(fields, "name"));
    }
}
