package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Tail} asks.
 *
 * @param task The task.
 * @param log The log's name.
 * @param last How many of its last lines to begin with, or {@code null} for its first line.
 * @param formatted Whether to show the lines as the task's agent shows them.
 */
public record TailRequest(
        String task, String log, @Nullable Integer last, @Nullable Boolean formatted) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming the first field that is missing or of another type.
     */
    public static TailRequest from(final Map<String, Object> fields) {
        return new TailRequest(
                RequestFields.text(fields, "task"),
                RequestFields.text(fields, "log"),
                RequestFields.optionalInt(fields, "last"),
                RequestFields.optionalFlag(fields, "formatted"));
    }

    /**
     * Whether the lines are shown as the task's agent shows them.
     *
     * @return True only for a formatted sent as {@code true}.
     */
    public boolean formattedAsked() {
        return Boolean.TRUE.equals(formatted);
    }
}
