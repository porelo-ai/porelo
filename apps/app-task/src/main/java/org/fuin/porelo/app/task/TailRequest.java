package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Tail} asks, read leniently: whether it is malformed is judged only after
 * its log is found, by {@link #malformed}.
 *
 * @param task The task; "" when the call sent no string.
 * @param log The log's name; "" when the call sent no string.
 * @param last How many of its last lines to begin with, or {@code null} for its first line.
 * @param formatted Whether to show the lines as the task's agent shows them.
 */
public record TailRequest(
        String task, String log, @Nullable Integer last, @Nullable Boolean formatted) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request; a last that is no whole number within an int reads as {@code null}.
     */
    public static TailRequest from(final Map<String, Object> fields) {
        return new TailRequest(
                RequestFields.text(fields, "task"),
                RequestFields.text(fields, "log"),
                LastLines.read(fields),
                RequestFields.optionalFlag(fields, "formatted"));
    }

    /**
     * Names the call's malformed field: a last that is sent and is no whole number within an int.
     *
     * @param fields What the call carried.
     * @return The refusal, or {@code null} for a call that is well formed.
     */
    public static @Nullable BadRequest malformed(final Map<String, Object> fields) {
        return LastLines.malformed(fields);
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
