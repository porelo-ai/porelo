package org.fuin.porelo.app.task;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * Where the next page of {@code Records} starts, as a reply gave it.
 *
 * @param asOf When the reading began.
 * @param startedAt The next record's start.
 * @param task The next record's task.
 */
public record RecordsFrom(Instant asOf, String startedAt, String task) {

    /**
     * Reads a position a call may carry.
     *
     * @param fields What the call carried.
     * @param name The field it is carried in.
     * @return The position, or {@code null} when the call sent none.
     * @throws BadRequest Naming the field for one that is no position.
     */
    public static @Nullable RecordsFrom read(final Map<String, Object> fields, final String name) {
        return RequestFields.optionalObject(fields, name, RecordsFrom::of);
    }

    private static RecordsFrom of(final Map<String, Object> position) {
        final String asOf = RequestFields.text(position, "asOf");
        try {
            return new RecordsFrom(
                    Instant.parse(asOf),
                    RequestFields.text(position, "startedAt"),
                    RequestFields.text(position, "task"));
        } catch (DateTimeParseException ex) {
            throw new BadRequest("asOf");
        }
    }
}
