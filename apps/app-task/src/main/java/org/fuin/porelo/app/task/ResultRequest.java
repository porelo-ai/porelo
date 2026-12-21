package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * A call that asks for the file a task handed back.
 *
 * @param task The task.
 * @param now Whether to take the newest file from the task's box first.
 */
public record ResultRequest(String task, @Nullable Boolean now) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static ResultRequest from(final Map<String, Object> fields) {
        return new ResultRequest(
                RequestFields.text(fields, "task"), RequestFields.optionalFlag(fields, "now"));
    }

    /**
     * Whether the call asks for a take first.
     *
     * @return True only for {@code now} sent as {@code true}.
     */
    public boolean takeFirst() {
        return Boolean.TRUE.equals(now);
    }
}
