package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code TakeBack} asks.
 *
 * @param task The task's container name.
 * @param name The handed-in file's name.
 */
public record TakeBackRequest(String task, String name) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static TakeBackRequest from(final Map<String, Object> fields) {
        return new TakeBackRequest(
                RequestFields.text(fields, "task"), RequestFields.text(fields, "name"));
    }
}
