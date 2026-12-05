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
 * @param opening Who opened it, from which branch of whose repository, into which branch and when;
 *     each field absent where the forge does not say.
 */
public record PullRequestRow(
        String url,
        long number,
        String title,
        String head,
        ReviewFacts.State state,
        PullRequestOpening opening) {

    /**
     * Refuses a row without an address, a head, a state or its opening.
     *
     * @param url The address.
     * @param number The number.
     * @param title The title.
     * @param head The head commit.
     * @param state The state.
     * @param opening Its opening.
     */
    public PullRequestRow {
        Answers.required(url, "url");
        Objects.requireNonNull(title, "title");
        Answers.required(head, "head");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(opening, "opening");
    }
}
