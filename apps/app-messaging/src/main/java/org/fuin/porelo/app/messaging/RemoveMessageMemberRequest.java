package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code RemoveMessageMember} asks.
 *
 * @param project The project whose conversation the person leaves; "" when the call sent no string.
 * @param person Whom, as join was given; "" when the call sent no string.
 */
public record RemoveMessageMemberRequest(String project, String person) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static RemoveMessageMemberRequest from(final Map<String, Object> fields) {
        return new RemoveMessageMemberRequest(
                RequestFields.text(fields, "project"), RequestFields.text(fields, "person"));
    }
}
