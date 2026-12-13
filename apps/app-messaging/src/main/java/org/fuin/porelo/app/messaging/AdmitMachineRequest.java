package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code AdmitMachine} asks.
 *
 * @param project The project whose conversation the machine is let into; "" when the call sent no
 *     string.
 * @param machine The machine, by the name its transport goes by; "" when the call sent no string.
 */
public record AdmitMachineRequest(String project, String machine) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static AdmitMachineRequest from(final Map<String, Object> fields) {
        return new AdmitMachineRequest(
                RequestFields.text(fields, "project"), RequestFields.text(fields, "machine"));
    }
}
