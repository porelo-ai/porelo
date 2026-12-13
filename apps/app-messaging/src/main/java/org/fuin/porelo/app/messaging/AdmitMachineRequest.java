package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code AdmitMachine} asks.
 *
 * @param project The project whose conversation the machine is let into.
 * @param machine The machine, by the name its transport goes by.
 */
public record AdmitMachineRequest(String project, String machine) {

    /**
     * Reads a call, refusing a field that is missing or of another type.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static AdmitMachineRequest from(final Map<String, Object> fields) {
        return new AdmitMachineRequest(
                RequestFields.text(fields, "project"), RequestFields.text(fields, "machine"));
    }
}
