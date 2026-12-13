package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code RoomMembersPage} asks.
 *
 * @param project The project the reading is of; "" when the call sent no string.
 * @param reading The reading's name; "" when the call sent no string.
 * @param from Where the page starts.
 */
public record RoomMembersPageRequest(String project, String reading, long from) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws org.fuin.porelo.app.base.BadRequest Naming {@code from} when it is absent or no whole
     *     number.
     */
    public static RoomMembersPageRequest from(final Map<String, Object> fields) {
        return new RoomMembersPageRequest(
                RequestFields.text(fields, "project"),
                RequestFields.text(fields, "reading"),
                RequestFields.number(fields, "from"));
    }
}
