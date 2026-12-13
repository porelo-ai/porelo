package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Backups} asks.
 *
 * @param project The project's name; "" when the call named none.
 * @param repository The repository whose backups are listed, or {@code null} for the project's own.
 */
public record BackupsRequest(String project, @Nullable String repository) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a repository that is empty or no string reads as {@code null}.
     */
    public static BackupsRequest from(final Map<String, Object> fields) {
        return new BackupsRequest(
                RequestFields.text(fields, "project"), RequestFields.empty(fields, "repository"));
    }

    /**
     * The repository whose backups are listed.
     *
     * @return The one named, or the project's own, which bears the project's name.
     */
    public String repositoryOrOwn() {
        return repository == null ? project : repository;
    }
}
