package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code DismissMachine} asks.
 *
 * @param project The project the machine is taken out through.
 * @param machine The machine, by the name its transport goes by.
 */
public record DismissMachineRequest(String project, String machine) {

    /**
     * Reads a call, refusing a field that is missing or of another type.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static DismissMachineRequest from(final Map<String, Object> fields) {
        return new DismissMachineRequest(
                RequestFields.text(fields, "project"), RequestFields.text(fields, "machine"));
    }
}
