package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Held} asks.
 *
 * @param task The one task whose mailbox is listed, or {@code null} for every task, as an empty one
 *     is.
 */
public record HeldRequest(@Nullable String task) {

    /**
     * Reads a call, refusing a field that is missing or of another type.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static HeldRequest from(final Map<String, Object> fields) {
        return new HeldRequest(RequestFields.empty(fields, "task"));
    }
}
