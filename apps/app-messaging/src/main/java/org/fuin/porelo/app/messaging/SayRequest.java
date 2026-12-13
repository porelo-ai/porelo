package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Say} asks.
 *
 * @param task The task the person speaks through.
 * @param peer Whom it is for.
 * @param kind What kind of message.
 * @param text What it says.
 * @param context The conversation it belongs to, or {@code null} for a new one, as an empty one is.
 */
public record SayRequest(
        String task, String peer, String kind, String text, @Nullable String context) {

    /**
     * Reads a call, refusing a field that is missing or of another type.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static SayRequest from(final Map<String, Object> fields) {
        return new SayRequest(
                RequestFields.text(fields, "task"),
                RequestFields.text(fields, "peer"),
                RequestFields.text(fields, "kind"),
                RequestFields.text(fields, "text"),
                RequestFields.empty(fields, "context"));
    }
}
