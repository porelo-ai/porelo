package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code JoinMessages} asks.
 *
 * @param project The project whose conversation the person joins; "" when the call sent no string.
 * @param person Whom the account is for; "" when the call sent no string.
 * @param reset Whether to give an existing account a new password, or {@code null} when the call
 *     sent no boolean.
 */
public record JoinMessagesRequest(String project, String person, @Nullable Boolean reset) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static JoinMessagesRequest from(final Map<String, Object> fields) {
        return new JoinMessagesRequest(
                RequestFields.text(fields, "project"),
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
