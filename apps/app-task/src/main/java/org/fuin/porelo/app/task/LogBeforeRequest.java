package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code LogBefore} asks.
 *
 * @param task The task's container name.
 * @param log The log's name.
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
     * Reads a call, refusing in the order lines, before, of, task, log, formatted.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest For the first of these that is missing or wrong.
     */
    public static LogBeforeRequest from(final Map<String, Object> fields) {
        final int lines = lines(fields);
        final long before = before(fields);
        final String of = RequestFields.text(fields, "of");
        return new LogBeforeRequest(
                RequestFields.text(fields, "task"),
                RequestFields.text(fields, "log"),
                of,
                before,
                lines,
                RequestFields.optionalFlag(fields, "formatted"));
    }

    /**
     * Reads how many lines a page back is asked for.
     *
     * @param fields What the call carried.
     * @return The count.
     * @throws BadRequest Naming {@code lines} for one that is missing or not from 1 to {@link
     *     #MOST_LINES}.
     */
    static int lines(final Map<String, Object> fields) {
        final int lines = RequestFields.wholeInt(fields, "lines");
        if (lines < 1 || lines > MOST_LINES) {
            throw new BadRequest("lines");
        }
        return lines;
    }

    /**
     * Reads the position a page back ends before.
     *
     * @param fields What the call carried.
     * @return The position.
     * @throws BadRequest Naming {@code before} for one that is missing or below 0.
     */
    static long before(final Map<String, Object> fields) {
        final long before = RequestFields.number(fields, "before");
        if (before < 0) {
            throw new BadRequest("before");
        }
        return before;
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
