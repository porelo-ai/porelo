package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code JoinMessages} asks.
 *
 * @param project The project whose conversation the person joins.
 * @param conversation The conversation, as the starts of its tasks named it.
 * @param person Whom the account is for.
 * @param reset Whether to give an existing account a new password, or {@code null} when the call
 *     sent no boolean.
 */
public record JoinMessagesRequest(
        String project, String conversation, String person, @Nullable Boolean reset) {

    /**
     * Reads a call, refusing a field that is missing or of another type.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static JoinMessagesRequest from(final Map<String, Object> fields) {
        return new JoinMessagesRequest(
                RequestFields.text(fields, "project"),
                RequestFields.text(fields, "conversation"),
                RequestFields.text(fields, "person"),
                RequestFields.optionalFlag(fields, "reset"));
    }

    /**
     * Returns whether an existing account gets a new password.
     *
     * @return True only when the call sent {@code reset: true}.
     */
    public boolean resets() {
        return Boolean.TRUE.equals(reset);
    }
}
