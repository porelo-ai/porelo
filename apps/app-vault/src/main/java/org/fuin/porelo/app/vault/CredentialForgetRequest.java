package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code CredentialForget} asks.
 *
 * @param id The credential record.
 */
public record CredentialForgetRequest(String id) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static CredentialForgetRequest from(final Map<String, Object> fields) {
        return new CredentialForgetRequest(RequestFields.text(fields, "id"));
    }
}
