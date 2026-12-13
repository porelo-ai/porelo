package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code CredentialReplace} asks.
 *
 * @param name The vault entry.
 * @param value Its new value; a secret.
 */
public record CredentialReplaceRequest(String name, String value) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static CredentialReplaceRequest from(final Map<String, Object> fields) {
        return new CredentialReplaceRequest(
                RequestFields.text(fields, "name"), RequestFields.text(fields, "value"));
    }

    /**
     * Names the request without its value.
     *
     * @return The entry, and that a value is carried.
     */
    @Override
    public String toString() {
        return "CredentialReplaceRequest[name=" + name + ", value=(the entry's new value)]";
    }
}
