package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code ScreenBefore} asks.
 *
 * @param task The task.
 * @param of What the position is a position in.
 * @param before A position the caller was given, 0 or larger.
 * @param lines How many lines at most, from 1 to {@link LogBeforeRequest#MOST_LINES}.
 * @param escapes Whether to keep the escapes, for a client that draws them.
 */
public record ScreenBeforeRequest(
        String task, String of, long before, int lines, @Nullable Boolean escapes) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming the first field that is missing or wrong, in the order lines,
     *     before, of, task, escapes.
     */
    public static ScreenBeforeRequest from(final Map<String, Object> fields) {
        // In the order a log's page back is refused in.
        final int lines = LogBeforeRequest.lines(fields);
        final long before = LogBeforeRequest.before(fields);
        final String of = RequestFields.text(fields, "of");
        return new ScreenBeforeRequest(
                RequestFields.text(fields, "task"),
                of,
                before,
                lines,
                RequestFields.optionalFlag(fields, "escapes"));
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
