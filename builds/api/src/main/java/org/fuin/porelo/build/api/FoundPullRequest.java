package org.fuin.porelo.build.api;

import org.jspecify.annotations.Nullable;

/**
 * The open pull request found from a branch.
 *
 * @param url Its https address.
 * @param number Its number at the forge; {@code null} where the adapter does not say.
 */
public record FoundPullRequest(String url, @Nullable Long number) {

    /**
     * Refuses an answer without an address, or with a number that is none.
     *
     * @param url The address.
     * @param number Its number, or {@code null}.
     */
    public FoundPullRequest {
        Answers.required(url, "url");
        Answers.number(number);
    }
}
