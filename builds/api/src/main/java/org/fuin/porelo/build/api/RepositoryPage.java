package org.fuin.porelo.build.api;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of an organization's repositories.
 *
 * @param repositories The page's repositories.
 * @param cursor Where the next page starts; {@code null} after the last.
 */
public record RepositoryPage(List<Repository> repositories, @Nullable String cursor) {

    /**
     * Copies the list and refuses a blank cursor.
     *
     * @param repositories The repositories.
     * @param cursor The next page's cursor, or {@code null}.
     */
    public RepositoryPage {
        repositories = Answers.list(repositories, "repositories");
        cursor = Answers.cursor(cursor);
    }
}
