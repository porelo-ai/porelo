package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code LogBefore} asks.
 *
 * @param task The task's container name; "" when the call sent none.
 * @param log The log's name; "" when the call sent none.
 * @param of What the position is a position in, as Tail named it.
 * @param before A position the caller was given, 0 or larger.
 * @param lines How many lines at most, from 1 to {@link #MOST_LINES}.
 * @param formatted Whether to show the lines as the task's agent shows them.
 */
public record LogBeforeRequest(
        String task, String log, String of, long before, int lines, @Nullable Boolean formatted) {

    /** The most lines a page back answers. */
    public static final int MOST_LINES = 1000;

    /**
     * Reads a call, refusing in the order lines, before, of.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest For the first of these that is wrong.
     */
    public static LogBeforeRequest from(final Map<String, Object> fields) {
        final String task = RequestFields.text(fields, "task");
        final String log = RequestFields.text(fields, "log");
        final Integer lines = RequestFields.optionalInt(fields, "lines");
        if (lines == null || lines < 1 || lines > MOST_LINES) {
            throw new BadRequest("lines");
        }
        final long before = RequestFields.number(fields, "before");
        if (before < 0) {
            throw new BadRequest("before");
        }
        if (!(fields.get("of") instanceof String of)) {
            throw new BadRequest("of");
        }
        return new LogBeforeRequest(
                task, log, of, before, lines, RequestFields.optionalFlag(fields, "formatted"));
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
