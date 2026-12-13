package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code FirstStart} asks.
 *
 * @param checkout The checkout's path; "" when none or no string was sent.
 * @param proxy The caller's proxy settings, those sent as strings, or {@code null} when none or no
 *     map was sent.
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
                RequestFields.text(fields, "checkout"), proxies(fields.get("proxy")));
    }

    /** The proxy settings sent as text; a value of another type is one no lookup reads. */
    static @Nullable Map<String, String> proxies(final @Nullable Object sent) {
        if (!(sent instanceof Map<?, ?> map)) {
            return null;
        }
        final Map<String, String> proxies = new java.util.LinkedHashMap<>();
        map.forEach(
                (name, value) -> {
                    if (name instanceof String key && value instanceof String text) {
                        proxies.put(key, text);
                    }
                });
        return java.util.Collections.unmodifiableMap(proxies);
    }
}
