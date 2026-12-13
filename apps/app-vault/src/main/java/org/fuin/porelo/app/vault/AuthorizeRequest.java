package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code Authorize} asks.
 *
 * @param name The vault entry a person grants.
 */
public record AuthorizeRequest(String name) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static AuthorizeRequest from(final Map<String, Object> fields) {
        return new AuthorizeRequest(RequestFields.text(fields, "name"));
    }
}
