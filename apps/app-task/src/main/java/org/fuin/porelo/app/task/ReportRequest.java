package org.fuin.porelo.app.task;

import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.app.taskstate.TaskReports;

/**
 * What a call of {@code Report} asks.
 *
 * @param task The task reporting.
 * @param kind The report's kind.
 * @param text The report's text.
 */
public record ReportRequest(String task, String kind, String text) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming a field Report does not take, by name, then the first field that is
     *     missing or of another type, then a kind and then a text the host does not keep.
     */
    public static ReportRequest from(final Map<String, Object> fields) {
        RequestFields.onlyKnown(fields, Set.of("task", "kind", "text"));
        final ReportRequest read =
                new ReportRequest(
                        RequestFields.text(fields, "task"),
                        RequestFields.text(fields, "kind"),
                        RequestFields.text(fields, "text"));
        if (!TaskReports.validKind(read.kind())) {
            throw new BadRequest("kind");
        }
        if (!TaskReports.validText(read.text())) {
            throw new BadRequest("text");
        }
        return read;
    }
}
