package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code RemoveFromDefault} asks.
 *
 * @param name The repository's name in 'default'; "" when the call named none.
 */
public record RemoveFromDefaultRequest(String name) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static RemoveFromDefaultRequest from(final Map<String, Object> fields) {
        return new RemoveFromDefaultRequest(RequestFields.text(fields, "name"));
    }
}
