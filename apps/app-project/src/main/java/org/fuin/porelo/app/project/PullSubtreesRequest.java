package org.fuin.porelo.app.project;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code PullSubtrees} asks.
 *
 * @param checkout A path on this machine, or {@code null}.
 * @param project With no checkout, the project's name.
 * @param repository With no checkout, the repository's name in it.
 * @param directories The subtrees' directories.
 */
public record PullSubtreesRequest(
        @Nullable String checkout,
        @Nullable String project,
        @Nullable String repository,
        List<String> directories) {

    /** Constructor. */
    public PullSubtreesRequest {
        directories = List.copyOf(directories);
    }

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws org.fuin.porelo.app.base.BadRequest For a field that cannot be read, and as {@link
     *     SubtreePlace#named} says.
     */
    public static PullSubtreesRequest from(final Map<String, Object> fields) {
        final PullSubtreesRequest request =
                new PullSubtreesRequest(
                        RequestFields.absent(fields, "checkout"),
                        RequestFields.absent(fields, "project"),
                        RequestFields.absent(fields, "repository"),
                        named(RequestFields.strings(fields, "directories")));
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

    private static List<String> named(final List<String> directories) {
        if (directories.isEmpty()) {
            throw new BadRequest("directories");
        }
        return directories;
    }
}
