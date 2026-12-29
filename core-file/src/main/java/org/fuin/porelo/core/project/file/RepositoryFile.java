package org.fuin.porelo.core.project.file;

import org.jspecify.annotations.Nullable;

/**
 * A repository's {@code porelo.yml}, or the local {@code .porelo.yml}: what the repository needs to
 * be built in, and nothing else.
 *
 * @param image What a task's container is built from ({@code image}), required where nothing else
 *     may stand beside it.
 * @param view The virtual screen each task has ({@code view}), or {@code null} when the file asks
 *     for none or may not.
 */
public record RepositoryFile(@Nullable Image image, @Nullable View view) {

    /**
     * Constructor for a file that names its image alone.
     *
     * @param image What a task's container is built from.
     */
    public RepositoryFile(final @Nullable Image image) {
        this(image, null);
    }
}
