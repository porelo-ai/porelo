package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code MessageMembers} asks.
 *
 * @param project The project whose conversation's members are listed.
 */
public record MessageMembersRequest(String project) {

    /**
     * Reads a call, refusing a field that is missing or of another type.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static MessageMembersRequest from(final Map<String, Object> fields) {
        return new MessageMembersRequest(RequestFields.text(fields, "project"));
    }
}
