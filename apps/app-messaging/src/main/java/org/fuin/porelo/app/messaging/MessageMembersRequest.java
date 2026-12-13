package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code MessageMembers} asks.
 *
 * @param project The project whose conversation's members are listed; "" when the call sent no
 *     string.
 */
public record MessageMembersRequest(String project) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static MessageMembersRequest from(final Map<String, Object> fields) {
        return new MessageMembersRequest(RequestFields.text(fields, "project"));
    }
}
