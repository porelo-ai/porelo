package org.fuin.porelo.app.task;

import org.jspecify.annotations.Nullable;

/**
 * Where a started task works, as a start names it: exactly one of the three is set.
 *
 * @param gatePush A push waiting at the project's gate.
 * @param pullRequest A pull request's address.
 * @param ownPullRequest The task's own pull request, open from its branch.
 */
public record StartPlace(
        @Nullable GatePush gatePush,
        @Nullable String pullRequest,
        @Nullable Boolean ownPullRequest) {

    /**
     * A push waiting at the gate, by its name.
     *
     * @param repository Its repository, or {@code null} for the project's one.
     * @param name The push's name.
     * @param commit The commit it is pinned to, or {@code null} for its head.
     */
    public record GatePush(@Nullable String repository, String name, @Nullable String commit) {}
}
