package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code RoomMembers} asks.
 *
 * @param project The project whose conversation is read.
 * @param conversation The conversation, as the starts of its tasks named it.
 */
public record RoomMembersRequest(String project, String conversation) {

    /**
     * Reads a call, refusing a field that is missing or of another type.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static RoomMembersRequest from(final Map<String, Object> fields) {
        return new RoomMembersRequest(
                RequestFields.text(fields, "project"), RequestFields.text(fields, "conversation"));
    }
}
