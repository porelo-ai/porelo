package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code SyncUpstream} asks.
 *
 * @param project The project's name; "" when the call named none.
 * @param repository The repository measured, or {@code null} for the project's own.
 */
public record SyncUpstreamRequest(String project, @Nullable String repository) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a repository that is empty or no string reads as {@code null}.
     */
    public static SyncUpstreamRequest from(final Map<String, Object> fields) {
        return new SyncUpstreamRequest(
                RequestFields.text(fields, "project"), RequestFields.empty(fields, "repository"));
    }
}
