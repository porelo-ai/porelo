package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code JoinMessages} asks.
 *
 * @param project The project whose conversation the person joins.
 * @param conversation The conversation, as the starts of its tasks named it.
 * @param person Whom the account is for.
 */
public record JoinMessagesRequest(String project, String conversation, String person) {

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
                RequestFields.text(fields, "person"));
    }
}
