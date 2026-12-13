package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code RemoveProject} asks.
 *
 * @param name The project's name; "" when the call named none.
 * @param dryRun Whether to say what would go and remove nothing; {@code null} reads as false.
 * @param force Whether to remove it although work waits for review; {@code null} reads as false.
 */
public record RemoveProjectRequest(String name, @Nullable Boolean dryRun, @Nullable Boolean force) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static RemoveProjectRequest from(final Map<String, Object> fields) {
        return new RemoveProjectRequest(
                RequestFields.text(fields, "name"),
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
     * Whether the project goes although work waits for review.
     *
     * @return True only for a force sent as {@code true}.
     */
    public boolean forced() {
        return Boolean.TRUE.equals(force);
    }
}
