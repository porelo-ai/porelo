package org.fuin.porelo.app.task;

import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.app.base.TaskReports;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Report} asks, read leniently: whether it is malformed is judged only after
 * the caller is known to be the task, by {@link #malformed}.
 *
 * @param task The task reporting; "" when the call sent no string.
 * @param kind The report's kind; "" when the call sent no string.
 * @param text The report's text; "" when the call sent no string.
 */
public record ReportRequest(String task, String kind, String text) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static ReportRequest from(final Map<String, Object> fields) {
        return new ReportRequest(
                RequestFields.text(fields, "task"),
                RequestFields.text(fields, "kind"),
                RequestFields.text(fields, "text"));
    }

    /**
     * Names the call's first malformed field: one Report does not take, by name, then a kind and
     * then a text the host does not keep.
     *
     * @param fields What the call carried.
     * @return The refusal, or {@code null} for a call that is well formed.
     */
    public static @Nullable BadRequest malformed(final Map<String, Object> fields) {
        try {
            RequestFields.onlyKnown(fields, Set.of("task", "kind", "text"));
        } catch (final BadRequest unknown) {
            return unknown;
        }
        final ReportRequest read = from(fields);
        if (!TaskReports.validKind(read.kind())) {
            return new BadRequest("kind");
        }
        if (!TaskReports.validText(read.text())) {
            return new BadRequest("text");
        }
        return null;
    }
}
