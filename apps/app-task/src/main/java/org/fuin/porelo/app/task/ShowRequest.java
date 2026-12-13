package org.fuin.porelo.app.task;

import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Show} asks, read leniently: whether it is malformed is judged only after
 * the caller is known to be the task, by {@link #malformed}.
 *
 * @param task The task showing; "" when the call sent no string.
 * @param path The file in its workspace; "" when the call sent no string, which {@link #malformed}
 *     names.
 */
public record ShowRequest(String task, String path) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static ShowRequest from(final Map<String, Object> fields) {
        return new ShowRequest(
                RequestFields.text(fields, "task"), RequestFields.text(fields, "path"));
    }

    /**
     * Names the call's first malformed field: one Show does not take, by name, then a path that is
     * no string. An empty path is well formed, and refused as no file in the workspace.
     *
     * @param fields What the call carried.
     * @return The refusal, or {@code null} for a call that is well formed.
     */
    public static @Nullable BadRequest malformed(final Map<String, Object> fields) {
        try {
            RequestFields.onlyKnown(fields, Set.of("task", "path"));
        } catch (final BadRequest unknown) {
            return unknown;
        }
        return fields.get("path") instanceof String ? null : new BadRequest("path");
    }
}
