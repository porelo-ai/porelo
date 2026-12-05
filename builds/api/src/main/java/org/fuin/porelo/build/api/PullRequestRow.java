package org.fuin.porelo.build.api;

import java.util.Objects;

/**
 * One pull request of a repository, as the review service lists it.
 *
 * @param url Its https address.
 * @param number Its number at the forge.
 * @param title Its title.
 * @param head The full commit id of its head.
 * @param state Where it stands.
 */
public record PullRequestRow(
        String url, long number, String title, String head, ReviewFacts.State state) {

    /**
     * Refuses a row without an address, a head or a state.
     *
     * @param url The address.
     * @param number The number.
     * @param title The title.
     * @param head The head commit.
     * @param state The state.
     */
    public PullRequestRow {
        Answers.required(url, "url");
        Objects.requireNonNull(title, "title");
        Answers.required(head, "head");
        Objects.requireNonNull(state, "state");
    }
}
