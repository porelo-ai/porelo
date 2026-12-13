package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code RemoveMessageMember} asks.
 *
 * @param project The project whose conversation the person leaves.
 * @param person Whom, as join was given.
 */
public record RemoveMessageMemberRequest(String project, String person) {

    /**
     * Reads a call, refusing a field that is missing or of another type.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static RemoveMessageMemberRequest from(final Map<String, Object> fields) {
        return new RemoveMessageMemberRequest(
                RequestFields.text(fields, "project"), RequestFields.text(fields, "person"));
    }
}
