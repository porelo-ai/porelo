package org.fuin.porelo.app.project;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import org.fuin.porelo.app.base.BadRequest;
import org.jspecify.annotations.Nullable;

/**
 * Which repository a call about subtrees means: a checkout, or a project's repository.
 *
 * @param checkout A path on this machine, or {@code null}.
 * @param project With no checkout, the project's name.
 * @param repository With no checkout, the repository's name in it.
 */
public record SubtreePlace(
        @Nullable Path checkout, @Nullable String project, @Nullable String repository) {

    /**
     * Returns a checkout's place.
     *
     * @param path A path in it.
     * @return The place.
     */
    public static SubtreePlace checkout(final Path path) {
        return new SubtreePlace(path.toAbsolutePath().normalize(), null, null);
    }

    /**
     * Returns the place a call names, from its fields as its record read them.
     *
     * @param checkout The checkout, or {@code null}.
     * @param project The project, or {@code null}.
     * @param repository The repository, or {@code null}.
     * @return The place.
     * @throws BadRequest When not exactly one of the checkout and the project with its repository
     *     is given, or the checkout is no absolute path.
     */
    static SubtreePlace named(
            final @Nullable String checkout,
            final @Nullable String project,
            final @Nullable String repository) {
        if (checkout == null) {
            if (project == null) {
                throw new BadRequest(repository == null ? "checkout" : "project");
            }
            if (repository == null) {
                throw new BadRequest("repository");
            }
            return new SubtreePlace(null, project, repository);
        }
        if (project != null || repository != null) {
            throw new BadRequest("checkout");
        }
        try {
            final Path path = Path.of(checkout);
            if (path.isAbsolute()) {
                return new SubtreePlace(path, null, null);
            }
        } catch (final InvalidPathException ex) {
            // Refused as a relative one is.
        }
        throw new BadRequest("checkout");
    }
}
