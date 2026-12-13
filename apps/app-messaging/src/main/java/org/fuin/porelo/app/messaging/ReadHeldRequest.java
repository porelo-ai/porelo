package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code ReadHeld} asks.
 *
 * @param task The task whose mailbox holds the message; "" when the call sent no string.
 * @param id The message id or file name; "" when the call sent no string.
 */
public record ReadHeldRequest(String task, String id) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static ReadHeldRequest from(final Map<String, Object> fields) {
        return new ReadHeldRequest(
                RequestFields.text(fields, "task"), RequestFields.text(fields, "id"));
    }
}
