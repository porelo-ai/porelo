package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.fuin.porelo.gate.review.Right;
import org.junit.jupiter.api.Test;

/** The start a review makes. */
class ReviewerTaskStartTest {

    private static final String PULL_REQUEST = "https://forge.example/uc/shop/pull/7";

    @Test
    void aNewReviewNamesItsPlaceItsRightsAndItsClass() {
        assertThat(
                        ReviewerTaskStart.arguments(
                                "review-7",
                                PULL_REQUEST,
                                List.of(Right.REPLY, Right.OPEN_THREADS),
                                true,
                                "agent-a",
                                null))
                .containsExactly(
                        "task",
                        "start",
                        "review-7",
                        "--place",
                        PULL_REQUEST,
                        "--right",
                        "reply",
                        "--right",
                        "openThreads",
                        "--online",
                        "--agent",
                        "agent-a",
                        "--prompt",
                        ReviewerTaskStart.prompt(null));
    }

    // Harm: a task run again is refused, since a start cannot change the rights it has.
    @Test
    void aReviewRunAgainNamesNoRight() {
        assertThat(ReviewerTaskStart.arguments("review-7", PULL_REQUEST, null, false, null, null))
                .doesNotContain("--right", "--online", "--agent")
                .contains("--place", PULL_REQUEST);
    }

    // Harm: what a person adds takes the place of what every review is told.
    @Test
    void whatThePersonAddsFollowsTheBuiltInPrompt() {
        final String given = ReviewerTaskStart.prompt(null);

        assertThat(given).contains("Review the pull request");
        assertThat(ReviewerTaskStart.prompt("Look at the locks."))
                .startsWith(given)
                .endsWith("Look at the locks.");
        assertThat(ReviewerTaskStart.prompt("  ")).isEqualTo(given);
    }
}
