package org.fuin.porelo.gate;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Counts what a change lists, before git compares it with anything. */
final class ListedFiles {

    private final BoundedGit git;

    private final Path repository;

    ListedFiles(final BoundedGit git, final Path repository) {
        this.git = git;
        this.repository = repository;
    }

    /**
     * Refuses a change that lists more than the commit it began from and a limit.
     *
     * @param began The commit it began from; {@code null} for a change that holds its whole
     *     history.
     * @param commit The change's commit.
     * @param more The most bytes of names it may list beyond that one's.
     * @throws BoundedGit.Exceeded When it lists more, or takes git more than its limit.
     * @throws IOException When one of the two cannot be listed.
     */
    void judge(final @Nullable String began, final String commit, final long more)
            throws IOException {
        final long before = began == null ? 0 : listed(began, Long.MAX_VALUE - more);
        try {
            listed(commit, before + more);
        } catch (final BoundedGit.Exceeded ex) {
            if (ex.limit() != before + more) {
                // The limit of memory or of time, not of what it lists.
                throw ex;
            }
            throw new BoundedGit.Exceeded(more + 1, more);
        }
    }

    private long listed(final String commit, final long most) throws IOException {
        return git.count(
                most,
                List.of(
                        "--git-dir",
                        repository.toString(),
                        "ls-tree",
                        "-r",
                        "-t",
                        "-z",
                        "--name-only",
                        "--full-tree",
                        commit));
    }
}
