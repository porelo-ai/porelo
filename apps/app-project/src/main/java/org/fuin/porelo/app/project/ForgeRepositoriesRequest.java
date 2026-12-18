package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code ForgeRepositories} asks.
 *
 * @param instance The one instance asked, or {@code null} for every one.
 * @param search What a full name must hold, or {@code null} for every repository.
 * @param reading A reading to search again, or {@code null} for a new one.
 */
public record ForgeRepositoriesRequest(
        @Nullable String instance, @Nullable String search, @Nullable String reading) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming a field that is no string.
     */
    public static ForgeRepositoriesRequest from(final Map<String, Object> fields) {
        return new ForgeRepositoriesRequest(
                RequestFields.absent(fields, "instance"),
                RequestFields.absent(fields, "search"),
                RequestFields.absent(fields, "reading"));
    }
}
