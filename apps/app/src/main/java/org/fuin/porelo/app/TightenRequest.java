package org.fuin.porelo.app;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code Tighten} asks.
 *
 * @param dryRun Whether only to say what would change.
 */
public record TightenRequest(boolean dryRun) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a dryRun that is not {@code true} reads as false.
     */
    public static TightenRequest from(final Map<String, Object> fields) {
        return new TightenRequest(RequestFields.flag(fields, "dryRun"));
    }
}
