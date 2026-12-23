package org.fuin.porelo.build.api;

import org.jspecify.annotations.Nullable;

/**
 * A pull request a reader opened or found open.
 *
 * @param url Where a person reads it.
 * @param number Its number at the forge; {@code null} where the adapter does not say.
 * @param opened Whether this call opened it; {@code false} when it was already open.
 */
public record PullRequest(String url, @Nullable Long number, boolean opened) {

    /**
     * Refuses an answer without an address, or with a number that is none.
     *
     * @param url Where a person reads it.
     * @param number Its number, or {@code null}.
     * @param opened Whether this call opened it.
     */
    public PullRequest {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("a pull request without an address");
        }
        Answers.number(number);
    }
}
