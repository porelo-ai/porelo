package org.fuin.porelo.app.egress;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Decide} asks.
 *
 * @param task The task whose prompt is answered; "" when the call named none.
 * @param key The prompt's key, unchanged.
 * @param address The prompt's destination.
 * @param allow Whether to let it through; {@code null} reads as a deny.
 */
public record DecideRequest(String task, String key, String address, @Nullable Boolean allow) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; an allow that is no boolean reads as not sent.
     */
    public static DecideRequest from(final Map<String, Object> fields) {
        return new DecideRequest(
                RequestFields.text(fields, "task"),
                RequestFields.text(fields, "key"),
                RequestFields.text(fields, "address"),
                RequestFields.optionalFlag(fields, "allow"));
    }

    /**
     * Whether the answer lets the connection through.
     *
     * @return True only for an allow sent as {@code true}.
     */
    public boolean allowed() {
        return Boolean.TRUE.equals(allow);
    }
}
