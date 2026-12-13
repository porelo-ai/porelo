package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code Tell} asks.
 *
 * @param task The task told.
 * @param text What the person says.
 */
public record TellRequest(String task, String text) {

    /**
     * Reads a call, refusing a field that is missing or of another type.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static TellRequest from(final Map<String, Object> fields) {
        return new TellRequest(
                RequestFields.text(fields, "task"), RequestFields.text(fields, "text"));
    }
}
