package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code LiftStartsHold} asks.
 *
 * @param kind The hold's kind.
 * @param id The hold's id.
 */
public record LiftStartsHoldRequest(String kind, String id) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static LiftStartsHoldRequest from(final Map<String, Object> fields) {
        return new LiftStartsHoldRequest(
                RequestFields.text(fields, "kind"), RequestFields.text(fields, "id"));
    }
}
