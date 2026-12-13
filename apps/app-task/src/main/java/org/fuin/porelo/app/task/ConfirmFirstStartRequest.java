package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code ConfirmFirstStart} asks.
 *
 * @param checkout The checkout's path; "" when none or no string was sent.
 * @param hash The project file's hash as shown; "" when none or no string was sent.
 * @param proxy The caller's proxy settings, those sent as strings, or {@code null} when none or no
 *     map was sent.
 */
public record ConfirmFirstStartRequest(
        String checkout, String hash, @Nullable Map<String, String> proxy) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static ConfirmFirstStartRequest from(final Map<String, Object> fields) {
        return new ConfirmFirstStartRequest(
                RequestFields.text(fields, "checkout"),
                RequestFields.text(fields, "hash"),
                FirstStartRequest.proxies(fields.get("proxy")));
    }
}
