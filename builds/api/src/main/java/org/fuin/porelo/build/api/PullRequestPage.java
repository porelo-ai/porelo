package org.fuin.porelo.build.api;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of a repository's pull requests, newest first.
 *
 * @param pullRequests The page's pull requests.
 * @param cursor Where the next page starts; {@code null} after the last.
 */
public record PullRequestPage(List<PullRequestRow> pullRequests, @Nullable String cursor) {

    /**
     * Copies the list and refuses a blank cursor.
     *
     * @param pullRequests The pull requests.
     * @param cursor The next page's cursor, or {@code null}.
     */
    public PullRequestPage {
        pullRequests = Answers.list(pullRequests, "pull requests");
        cursor = Answers.cursor(cursor);
    }
}
