package org.fuin.porelo.build.api;

/**
 * A repository created, or the one found already there.
 *
 * @param url Its https address.
 * @param created Whether this call created it; {@code false} when it was already there.
 */
public record RepositoryCreated(String url, boolean created) {

    /**
     * Refuses an answer without an address.
     *
     * @param url The address.
     * @param created Whether this call created it.
     */
    public RepositoryCreated {
        Answers.required(url, "url");
    }
}
