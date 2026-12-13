package org.fuin.porelo.app.egress;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Reach} asks.
 *
 * @param task The task to answer for, or {@code null} for the machine.
 */
public record ReachRequest(@Nullable String task) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a task that is empty or no text reads as the machine.
     */
    public static ReachRequest from(final Map<String, Object> fields) {
        return new ReachRequest(RequestFields.empty(fields, "task"));
    }
}
