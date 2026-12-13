package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code FirstStart} asks.
 *
 * @param checkout The checkout's path.
 * @param proxy The caller's proxy settings, or {@code null} when none was sent.
 */
public record FirstStartRequest(String checkout, @Nullable Map<String, String> proxy) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static FirstStartRequest from(final Map<String, Object> fields) {
        return new FirstStartRequest(
                RequestFields.text(fields, "checkout"),
                RequestFields.optionalTexts(fields, "proxy"));
    }
}
