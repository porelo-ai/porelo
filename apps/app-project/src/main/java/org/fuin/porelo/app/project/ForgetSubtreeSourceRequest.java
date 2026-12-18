package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code ForgetSubtreeSource} asks.
 *
 * @param checkout A path on this machine, or {@code null}.
 * @param project With no checkout, the project's name.
 * @param repository With no checkout, the repository's name in it.
 * @param directory The subtree's directory.
 */
public record ForgetSubtreeSourceRequest(
        @Nullable String checkout,
        @Nullable String project,
        @Nullable String repository,
        String directory) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws org.fuin.porelo.app.base.BadRequest For a field that cannot be read, and as {@link
     *     SubtreePlace#named} says.
     */
    public static ForgetSubtreeSourceRequest from(final Map<String, Object> fields) {
        final ForgetSubtreeSourceRequest request =
                new ForgetSubtreeSourceRequest(
                        RequestFields.absent(fields, "checkout"),
                        RequestFields.absent(fields, "project"),
                        RequestFields.absent(fields, "repository"),
                        RequestFields.text(fields, "directory"));
        request.place();
        return request;
    }

    /**
     * Returns the repository it means.
     *
     * @return The place.
     */
    public SubtreePlace place() {
        return SubtreePlace.named(checkout, project, repository);
    }
}
