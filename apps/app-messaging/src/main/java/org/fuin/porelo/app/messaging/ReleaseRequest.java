package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Release} asks.
 *
 * @param task The task whose mailbox holds the message; "" when the call sent no string.
 * @param id The message id or file name; "" when the call sent no string.
 * @param refuse Whether to refuse it for good, or {@code null} when the call sent no boolean.
 * @param reason Why, in the person's words, or {@code null} when the call sent none, an empty one
 *     or one that is no string.
 */
public record ReleaseRequest(
        String task, String id, @Nullable Boolean refuse, @Nullable String reason) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static ReleaseRequest from(final Map<String, Object> fields) {
        return new ReleaseRequest(
                RequestFields.text(fields, "task"),
                RequestFields.text(fields, "id"),
                RequestFields.optionalFlag(fields, "refuse"),
                RequestFields.empty(fields, "reason"));
    }

    /**
     * Returns whether the message is refused for good.
     *
     * @return True only when the call sent {@code refuse: true}.
     */
    public boolean refused() {
        return Boolean.TRUE.equals(refuse);
    }
}
