package org.fuin.porelo.app.task;

import java.time.Instant;
import java.time.format.DateTimeParseException;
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
     * Takes a position a call may carry.
     *
     * @param sent What the call carried, or {@code null} when it sent none.
     * @return The position, or {@code null} for none.
     * @throws BadRequest Naming {@code from} for one whose reading's start is no time.
     */
    public static @Nullable RecordsFrom of(
            final org.fuin.porelo.contracts.daemon.taskhistory.@Nullable RecordsFrom sent) {
        if (sent == null) {
            return null;
        }
        try {
            return new RecordsFrom(Instant.parse(sent.asOf()), sent.startedAt(), sent.task());
        } catch (final DateTimeParseException ex) {
            throw new BadRequest("from");
        }
    }
}
