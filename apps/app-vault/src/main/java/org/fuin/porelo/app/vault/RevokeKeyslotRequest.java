package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code RevokeKeyslot} asks.
 *
 * @param id The keyslot.
 */
public record RevokeKeyslotRequest(String id) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static RevokeKeyslotRequest from(final Map<String, Object> fields) {
        return new RevokeKeyslotRequest(RequestFields.text(fields, "id"));
    }
}
