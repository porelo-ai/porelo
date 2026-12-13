package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code CredentialRemove} asks.
 *
 * @param name The vault entry.
 */
public record CredentialRemoveRequest(String name) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static CredentialRemoveRequest from(final Map<String, Object> fields) {
        return new CredentialRemoveRequest(RequestFields.text(fields, "name"));
    }
}
