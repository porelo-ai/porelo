package org.fuin.porelo.app.task;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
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
     * Reads the position a call carries in a field.
     *
     * @param fields What the call carried.
     * @param name The field that holds it.
     * @return It, or {@code null} for a first page.
     * @throws BadRequest Naming the field for one that is no position.
     */
    public static @Nullable RecordsFrom read(final Map<String, Object> fields, final String name) {
        final Object given = fields.get(name);
        if (given == null) {
            return null;
        }
        if (!(given instanceof Map<?, ?> position)
                || !(position.get("asOf") instanceof String asOf)
                || !(position.get("startedAt") instanceof String startedAt)
                || !(position.get("task") instanceof String task)) {
            throw new BadRequest(name);
        }
        try {
            return new RecordsFrom(Instant.parse(asOf), startedAt, task);
        } catch (DateTimeParseException ex) {
            throw new BadRequest(name);
        }
    }
}
