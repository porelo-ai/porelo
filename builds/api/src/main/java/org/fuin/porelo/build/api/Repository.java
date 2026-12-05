package org.fuin.porelo.build.api;

import org.jspecify.annotations.Nullable;

/**
 * One repository of an organization, as the directory service lists it.
 *
 * @param name The repository's name in its organization.
 * @param originalUrl The address a mirror was made from; {@code null} for one that is no mirror.
 */
public record Repository(String name, @Nullable String originalUrl) {

    /**
     * Refuses a repository without a name.
     *
     * @param name The name.
     * @param originalUrl The mirror's origin, or {@code null}.
     */
    public Repository {
        Answers.required(name, "name");
    }
}
