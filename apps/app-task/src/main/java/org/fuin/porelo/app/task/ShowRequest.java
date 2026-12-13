package org.fuin.porelo.app.task;

import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code Show} asks.
 *
 * @param task The task showing.
 * @param path The file in its workspace; an empty one is well formed, and refused as no file in the
 *     workspace.
 */
public record ShowRequest(String task, String path) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming a field Show does not take, by name, then the first field that is
     *     missing or of another type.
     */
    public static ShowRequest from(final Map<String, Object> fields) {
        RequestFields.onlyKnown(fields, Set.of("task", "path"));
        return new ShowRequest(
                RequestFields.text(fields, "task"), RequestFields.text(fields, "path"));
    }
}
