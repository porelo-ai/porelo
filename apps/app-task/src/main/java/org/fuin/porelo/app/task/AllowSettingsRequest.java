package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code AllowSettings} asks.
 *
 * @param repository The repository.
 * @param hash The settings' hash as shown.
 * @param project The project, or {@code null} when none was sent.
 */
public record AllowSettingsRequest(String repository, String hash, @Nullable String project) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static AllowSettingsRequest from(final Map<String, Object> fields) {
        return new AllowSettingsRequest(
                RequestFields.text(fields, "repository"),
                RequestFields.text(fields, "hash"),
                RequestFields.optionalText(fields, "project"));
    }

    /**
     * Returns the project, as CanStart reads it.
     *
     * @return Its name, "" for none.
     */
    public String projectNamed() {
        return project == null ? "" : project;
    }
}
