package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code ProposeProject} asks.
 *
 * @param project The project's name; "" when the call named none.
 * @param repository The repository proposed for; "" when the call named none.
 */
public record ProposeProjectRequest(String project, String repository) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static ProposeProjectRequest from(final Map<String, Object> fields) {
        return new ProposeProjectRequest(
                RequestFields.text(fields, "project"), RequestFields.text(fields, "repository"));
    }
}
