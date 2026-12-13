package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code SetUpMessages} asks.
 *
 * @param project The project whose conversation is set up.
 */
public record SetUpMessagesRequest(String project) {

    /**
     * Reads a call, refusing a field that is missing or of another type.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static SetUpMessagesRequest from(final Map<String, Object> fields) {
        return new SetUpMessagesRequest(RequestFields.text(fields, "project"));
    }
}
