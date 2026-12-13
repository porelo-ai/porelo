package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code RecordCalls} asks.
 *
 * @param project The project, never empty.
 * @param task The record's task; "" when the call sent none.
 * @param startedAt The record's start; "" when the call sent none.
 * @param updatedAt When the record was last changed as it was answered, or {@code null}.
 * @param from The first call to answer.
 */
public record RecordCallsRequest(
        String project, String task, String startedAt, @Nullable String updatedAt, long from) {

    /**
     * Reads a call, refusing in the order project, from.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest For an empty project or a from that is no whole number.
     */
    public static RecordCallsRequest from(final Map<String, Object> fields) {
        final String project = RequestFields.text(fields, "project");
        if (project.isEmpty()) {
            throw new BadRequest("project");
        }
        return new RecordCallsRequest(
                project,
                RequestFields.text(fields, "task"),
                RequestFields.text(fields, "startedAt"),
                RequestFields.optionalText(fields, "updatedAt"),
                RequestFields.number(fields, "from"));
    }
}
