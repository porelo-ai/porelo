package org.fuin.porelo.app.agents;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Ecosystems} asks.
 *
 * @param checkout The checkout to ask about, by its absolute path; {@code null} to list only the
 *     adapters. A value sent that is not a string reads as "", which names no checkout.
 */
public record EcosystemsRequest(@Nullable String checkout) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static EcosystemsRequest from(final Map<String, Object> fields) {
        return new EcosystemsRequest(
                fields.get("checkout") == null ? null : RequestFields.text(fields, "checkout"));
    }
}
