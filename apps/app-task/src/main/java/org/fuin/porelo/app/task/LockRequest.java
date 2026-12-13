package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Lock} asks.
 *
 * @param vault The vault the caller means, or {@code null} when it names none; a value sent that is
 *     no string reads as "", which names no vault this daemon owns.
 */
public record LockRequest(@Nullable String vault) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static LockRequest from(final Map<String, Object> fields) {
        return new LockRequest(RequestFields.textIfSent(fields, "vault"));
    }
}
