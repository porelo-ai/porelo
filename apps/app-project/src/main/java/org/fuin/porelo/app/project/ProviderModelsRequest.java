package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code ProviderModels} asks.
 *
 * @param project The project's name; "" when the call named none, which the method refuses.
 * @param repository The repository a start would be for, or {@code null} for project.yml alone.
 */
public record ProviderModelsRequest(String project, @Nullable String repository) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a repository that is empty or no string reads as {@code null}.
     */
    public static ProviderModelsRequest from(final Map<String, Object> fields) {
        return new ProviderModelsRequest(
                RequestFields.text(fields, "project"), RequestFields.empty(fields, "repository"));
    }
}
