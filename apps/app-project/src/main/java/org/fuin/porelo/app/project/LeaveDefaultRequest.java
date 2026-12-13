package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code LeaveDefault} asks.
 *
 * @param name The repository's name in 'default'; "" when the call named none.
 */
public record LeaveDefaultRequest(String name) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static LeaveDefaultRequest from(final Map<String, Object> fields) {
        return new LeaveDefaultRequest(RequestFields.text(fields, "name"));
    }
}
