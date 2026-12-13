package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call that names a task and nothing else asks: {@code Usage}, {@code Result}, {@code
 * RefreshTask}, {@code Stop}, {@code WorkHeld}, {@code Logs} and {@code HandIns}.
 *
 * @param task The task's container name; "" when the call named none or sent no string.
 */
public record TaskRequest(String task) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static TaskRequest from(final Map<String, Object> fields) {
        return new TaskRequest(RequestFields.text(fields, "task"));
    }
}
