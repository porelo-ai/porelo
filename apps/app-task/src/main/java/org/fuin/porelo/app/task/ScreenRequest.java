package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Screen} asks.
 *
 * @param task The task.
 * @param last How many lines, or {@code null} for the default.
 * @param escapes Whether to keep the escapes, for a client that draws them.
 */
public record ScreenRequest(String task, @Nullable Integer last, @Nullable Boolean escapes) {

    /** How many lines a screen shows when the call names none. */
    public static final int DEFAULT_LINES = 20;

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming the first field that is missing or of another type.
     */
    public static ScreenRequest from(final Map<String, Object> fields) {
        return new ScreenRequest(
                RequestFields.text(fields, "task"),
                RequestFields.optionalInt(fields, "last"),
                RequestFields.optionalFlag(fields, "escapes"));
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
