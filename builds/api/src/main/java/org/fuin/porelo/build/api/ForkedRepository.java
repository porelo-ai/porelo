package org.fuin.porelo.build.api;

/**
 * A fork made into the token's account, or the one found already there.
 *
 * @param repository The fork's https address.
 * @param forked Whether this call made it; {@code false} when it was already there.
 */
public record ForkedRepository(String repository, boolean forked) {

    /**
     * Refuses an answer without an address.
     *
     * @param repository The address.
     * @param forked Whether this call made it.
     */
    public ForkedRepository {
        Answers.required(repository, "repository");
    }
}
