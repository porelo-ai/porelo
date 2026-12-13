package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code DeleteBackup} asks.
 *
 * @param project The project's name; "" when the call named none.
 * @param bundle The bundle's path; "" when the call named none.
 * @param dryRun Whether to say what would happen and change nothing; {@code null} reads as false.
 */
public record DeleteBackupRequest(String project, String bundle, @Nullable Boolean dryRun) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static DeleteBackupRequest from(final Map<String, Object> fields) {
        return new DeleteBackupRequest(
                RequestFields.text(fields, "project"),
                RequestFields.text(fields, "bundle"),
                RequestFields.optionalFlag(fields, "dryRun"));
    }

    /**
     * Whether the call only asks what would happen.
     *
     * @return True only for a dryRun sent as {@code true}.
     */
    public boolean previewed() {
        return Boolean.TRUE.equals(dryRun);
    }
}
