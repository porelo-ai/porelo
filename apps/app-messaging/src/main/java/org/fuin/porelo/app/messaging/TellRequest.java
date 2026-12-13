package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code Tell} asks.
 *
 * @param task The task told; "" when the call sent no string.
 * @param text What the person says; "" when the call sent no string.
 */
public record TellRequest(String task, String text) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static TellRequest from(final Map<String, Object> fields) {
        return new TellRequest(
                RequestFields.text(fields, "task"), RequestFields.text(fields, "text"));
    }
}
