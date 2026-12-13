package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code RecordCalls} asks.
 *
 * @param project The project, never empty.
 * @param task The record's task.
 * @param startedAt The record's start.
 * @param updatedAt When the record was last changed as it was answered, or {@code null}.
 * @param from The first call to answer.
 */
public record RecordCallsRequest(
        String project, String task, String startedAt, @Nullable String updatedAt, long from) {

    /**
     * Reads a call, refusing in the order project, from, then the record's own fields.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest For an empty project, a from that is no whole number, or a field that is
     *     missing or of another type.
     */
    public static RecordCallsRequest from(final Map<String, Object> fields) {
        final String project = RequestFields.text(fields, "project");
        if (project.isEmpty()) {
            throw new BadRequest("project");
        }
        // The position before the record's own fields: the order a malformed call is answered in.
        final long from = RequestFields.number(fields, "from");
        return new RecordCallsRequest(
                project,
                RequestFields.text(fields, "task"),
                RequestFields.text(fields, "startedAt"),
                RequestFields.optionalText(fields, "updatedAt"),
                from);
    }
}
