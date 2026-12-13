package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/** The {@code last} field Tail and Screen take, read leniently and judged apart. */
final class LastLines {

    private LastLines() {}

    /** The count, or {@code null} when it is not sent or no whole number within an int. */
    static @Nullable Integer read(final Map<String, Object> fields) {
        return malformed(fields) == null ? RequestFields.optionalInt(fields, "last") : null;
    }

    /** A last that is sent and is no whole number within an int, or {@code null}. */
    static @Nullable BadRequest malformed(final Map<String, Object> fields) {
        try {
            RequestFields.optionalInt(fields, "last");
            return null;
        } catch (final BadRequest bad) {
            return bad;
        }
    }
}
