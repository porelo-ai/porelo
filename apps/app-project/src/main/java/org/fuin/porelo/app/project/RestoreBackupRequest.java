package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code RestoreBackup} asks.
 *
 * @param project The project's name; "" when the call named none.
 * @param repository The repository restored into, or {@code null} for the project's own.
 * @param bundle The bundle's path; "" when the call named none.
 * @param dryRun Whether to say what would happen and change nothing; {@code null} reads as false.
 * @param force Whether to proceed although unreviewed work would be destroyed; {@code null} reads
 *     as false.
 */
public record RestoreBackupRequest(
        String project,
        @Nullable String repository,
        String bundle,
        @Nullable Boolean dryRun,
        @Nullable Boolean force) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a repository that is empty or no string reads as {@code null}.
     */
    public static RestoreBackupRequest from(final Map<String, Object> fields) {
        return new RestoreBackupRequest(
                RequestFields.text(fields, "project"),
                RequestFields.empty(fields, "repository"),
                RequestFields.text(fields, "bundle"),
                RequestFields.optionalFlag(fields, "dryRun"),
                RequestFields.optionalFlag(fields, "force"));
    }

    /**
     * Whether the call only asks what would happen.
     *
     * @return True only for a dryRun sent as {@code true}.
     */
    public boolean previewed() {
        return Boolean.TRUE.equals(dryRun);
    }

    /**
     * Whether the call proceeds over unreviewed work.
     *
     * @return True only for a force sent as {@code true}.
     */
    public boolean forced() {
        return Boolean.TRUE.equals(force);
    }
}
