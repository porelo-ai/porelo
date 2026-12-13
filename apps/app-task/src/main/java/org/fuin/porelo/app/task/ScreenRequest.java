package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Screen} asks, read leniently: whether it is malformed is judged only after
 * its task is found, by {@link #malformed}.
 *
 * @param task The task; "" when the call sent no string.
 * @param last How many lines, or {@code null} for the default.
 * @param escapes Whether to keep the escapes, for a client that draws them.
 */
public record ScreenRequest(String task, @Nullable Integer last, @Nullable Boolean escapes) {

    /** How many lines a screen shows when the call names none. */
    public static final int DEFAULT_LINES = 20;

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request; a last that is no whole number within an int reads as {@code null}.
     */
    public static ScreenRequest from(final Map<String, Object> fields) {
        return new ScreenRequest(
                RequestFields.text(fields, "task"),
                LastLines.read(fields),
                RequestFields.optionalFlag(fields, "escapes"));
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
     * Returns how many lines to show.
     *
     * @return The count, {@link #DEFAULT_LINES} when the call sent none.
     */
    public int lines() {
        return last == null ? DEFAULT_LINES : last;
    }

    /**
     * Whether to keep the escapes.
     *
     * @return True only for escapes sent as {@code true}.
     */
    public boolean escapesAsked() {
        return Boolean.TRUE.equals(escapes);
    }
}
