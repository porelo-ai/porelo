package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.wire.varlink.VarlinkNumbers;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code ScreenBefore} asks, read leniently: whether it is malformed is judged only
 * after its task's name is, by {@link #malformed}.
 *
 * @param task The task; "" when the call sent no string.
 * @param of What the position is a position in; "" when the call sent no string.
 * @param before A position the caller was given; 0 when the call sent no whole number.
 * @param lines How many lines at most; 0 when the call sent no whole number within an int.
 * @param escapes Whether to keep the escapes, for a client that draws them.
 */
public record ScreenBeforeRequest(
        String task, String of, long before, int lines, @Nullable Boolean escapes) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static ScreenBeforeRequest from(final Map<String, Object> fields) {
        return new ScreenBeforeRequest(
                RequestFields.text(fields, "task"),
                RequestFields.text(fields, "of"),
                VarlinkNumbers.whole(fields.get("before")).orElse(0),
                VarlinkNumbers.wholeInt(fields.get("lines")).orElse(0),
                RequestFields.optionalFlag(fields, "escapes"));
    }

    /**
     * Names the call's first malformed field, in the order lines, before, of, as LogBefore does.
     *
     * @param fields What the call carried.
     * @return The refusal, or {@code null} for a call that is well formed.
     */
    public static @Nullable BadRequest malformed(final Map<String, Object> fields) {
        try {
            LogBeforeRequest.from(fields);
            return null;
        } catch (final BadRequest bad) {
            return bad;
        }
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
