package org.fuin.porelo.app;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Events} asks.
 *
 * @param since Only events at or after this instant, as the caller wrote it; {@code null} for all.
 */
public record EventsRequest(@Nullable String since) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a since that is absent, empty or not a string reads as {@code null}.
     */
    public static EventsRequest from(final Map<String, Object> fields) {
        return new EventsRequest(RequestFields.empty(fields, "since"));
    }
}
