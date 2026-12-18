package org.fuin.porelo.build.api;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of the repositories a forge account reaches. A page may hold no repository and still
 * name the next one, since a search is applied to each page the forge answered.
 *
 * @param repositories The page's repositories.
 * @param cursor Where the next page starts; {@code null} after the last.
 */
public record ReachablePage(List<ReachableRepository> repositories, @Nullable String cursor) {

    /**
     * Copies the list and refuses a blank cursor.
     *
     * @param repositories The repositories.
     * @param cursor The next page's cursor, or {@code null}.
     */
    public ReachablePage {
        repositories = Answers.list(repositories, "repositories");
        cursor = Answers.cursor(cursor);
    }
}
