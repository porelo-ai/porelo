package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Clear} asks.
 *
 * @param project The project cleared, or {@code null} for the whole account.
 * @param dryRun Whether to say what would go and remove nothing; {@code null} reads as false.
 * @param force Whether unreviewed work and running tasks go too; {@code null} reads as false.
 */
public record ClearRequest(
        @Nullable String project, @Nullable Boolean dryRun, @Nullable Boolean force) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a project that is empty or no string reads as {@code null}.
     */
    public static ClearRequest from(final Map<String, Object> fields) {
        return new ClearRequest(
                RequestFields.empty(fields, "project"),
                RequestFields.optionalFlag(fields, "dryRun"),
                RequestFields.optionalFlag(fields, "force"));
    }

    /**
     * Whether the call only asks what would go.
     *
     * @return True only for a dryRun sent as {@code true}.
     */
    public boolean previewed() {
        return Boolean.TRUE.equals(dryRun);
    }

    /**
     * Whether unreviewed work and running tasks go too.
     *
     * @return True only for a force sent as {@code true}.
     */
    public boolean forced() {
        return Boolean.TRUE.equals(force);
    }
}
