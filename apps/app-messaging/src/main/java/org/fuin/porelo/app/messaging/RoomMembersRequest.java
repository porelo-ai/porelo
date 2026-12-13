package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code RoomMembers} asks.
 *
 * @param project The project whose room is read; "" when the call sent no string.
 */
public record RoomMembersRequest(String project) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static RoomMembersRequest from(final Map<String, Object> fields) {
        return new RoomMembersRequest(RequestFields.text(fields, "project"));
    }
}
