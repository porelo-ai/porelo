package org.fuin.porelo.app.task;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Records} asks.
 *
 * @param project The project, never empty.
 * @param since From when, as {@link TaskRunRecords#parseSince} reads it.
 * @param from Where the page starts, or {@code null} for the first page.
 */
public record RecordsRequest(String project, String since, @Nullable RecordsFrom from) {

    /**
     * Reads a call, refusing in the order project, since, from.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest For an empty project, a since that is no time or a from that is no
     *     position.
     */
    public static RecordsRequest from(final Map<String, Object> fields) {
        final String project = RequestFields.text(fields, "project");
        if (project.isEmpty()) {
            throw new BadRequest("project");
        }
        final String since = RequestFields.text(fields, "since");
        if (TaskRunRecords.parseSince(since) == null) {
            throw new BadRequest("since");
        }
        return new RecordsRequest(project, since, RecordsFrom.read(fields, "from"));
    }

    /**
     * Returns the time the call names.
     *
     * @return It.
     */
    public Instant sinceTime() {
        return Objects.requireNonNull(
                TaskRunRecords.parseSince(since), "a since that is no time is refused when read");
    }
}
