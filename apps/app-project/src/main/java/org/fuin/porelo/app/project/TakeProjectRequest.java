package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code TakeProject} asks.
 *
 * @param project The project's name; "" when the call named none.
 */
public record TakeProjectRequest(String project) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static TakeProjectRequest from(final Map<String, Object> fields) {
        return new TakeProjectRequest(RequestFields.text(fields, "project"));
    }
}
