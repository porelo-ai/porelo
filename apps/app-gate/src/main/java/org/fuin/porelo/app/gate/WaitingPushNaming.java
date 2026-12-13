package org.fuin.porelo.app.gate;

import org.jspecify.annotations.Nullable;

/**
 * What a call of the review's own methods names to find a waiting push: the project, the repository
 * and the push's name, each read leniently as "" when the call sent no string.
 */
public interface WaitingPushNaming {

    /**
     * Returns the project's name.
     *
     * @return It, "" when the call named none.
     */
    String project();

    /**
     * Returns the repository as the call sent it.
     *
     * @return It, "" when the call sent no string.
     */
    String repository();

    /**
     * Returns the push's name.
     *
     * @return It, "" when the call sent no string.
     */
    String name();

    /**
     * Returns the repository the push is looked for in.
     *
     * @return Its name, or {@code null} when the call named none.
     */
    default @Nullable String repositoryNamed() {
        final String repository = repository();
        return repository.isEmpty() ? null : repository;
    }
}
