package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code Arrivals} asks.
 *
 * @param project The project's name.
 * @param repository The repository.
 */
public record ArrivalsRequest(String project, String repository) {

    /**
     * Reads a call, refusing a field that is missing or of another type.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static ArrivalsRequest from(final Map<String, Object> fields) {
        return new ArrivalsRequest(
                RequestFields.text(fields, "project"), RequestFields.text(fields, "repository"));
    }
}
