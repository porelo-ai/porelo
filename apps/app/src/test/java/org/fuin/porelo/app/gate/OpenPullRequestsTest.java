package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.api.PullRequestOpening;
import org.fuin.porelo.build.api.PullRequestPage;
import org.fuin.porelo.build.api.PullRequestRow;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.core.project.ServiceInstance;
import org.fuin.porelo.gate.review.CommentReading;
import org.fuin.porelo.gate.review.ForgeCredential;
import org.fuin.porelo.gate.review.ForgeInstance;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Which pull requests are open from a branch of the repository itself. */
class OpenPullRequestsTest {

    private static final String UPSTREAM = "https://forge.example/uc/shop.git";

    private static final ForgeInstance FORGE =
            new ForgeInstance(
                    "forge.example",
                    "forge-a",
                    CommentReading.EXTENDED,
                    new ServiceInstance("forge-a", "https://forge.example/", null));

    private final List<PullRequestPage> pages = new ArrayList<>();

    private final List<@Nullable String> asked = new ArrayList<>();

    private int closed;

    private final OpenPullRequests lookup =
            new OpenPullRequests(
                    new OpenPullRequests.Parts(
                            (adapter, api, credential, repository) ->
                                    new OpenPullRequests.Listing() {

                                        @Override
                                        public PullRequestPage page(final @Nullable String cursor) {
                                            asked.add(cursor);
                                            return pages.get(
                                                    Math.min(asked.size(), pages.size()) - 1);
                                        }

                                        @Override
                                        public void close() {
                                            closed++;
                                        }
                                    },
                            need -> new ForgeCredential("read-token", "lent-for-one-call")));

    // Harm: a second pull request of the branch is never named, or a fork's is taken for it.
    @Test
    void everyOneOfTheRepositorysOwnBranchIsFoundOverAllPagesAndNoOther() throws Exception {
        pages.add(
                new PullRequestPage(
                        List.of(
                                row(9, "fix", "uc", "release/2.1"),
                                row(8, "fix", "somebody", "main"),
                                row(7, "other", "uc", "main"),
                                row(6, "fix", null, "main"),
                                row(5, null, "uc", "main")),
                        "2"));
        pages.add(new PullRequestPage(List.of(row(4, "other", "uc", "main")), "3"));
        // Number 9 moved on to the last page while the list was read.
        pages.add(
                new PullRequestPage(
                        List.of(row(9, "fix", "uc", "release/2.1"), row(3, "fix", "UC", null)),
                        null));

        final List<OpenPullRequests.Open> found = lookup.all(FORGE, UPSTREAM, "fix");

        assertThat(found)
                .extracting(OpenPullRequests.Open::number)
                .as("the branch's own, newest first")
                .containsExactly(9L, 3L);
        assertThat(found)
                .extracting(OpenPullRequests.Open::target)
                .containsExactly("release/2.1", null);
        assertThat(asked).as("every page").containsExactly(null, "2", "3");
        assertThat(closed).as("the adapter ended").isEqualTo(1);
    }

    // Harm: "none is open" is said of a list of which only a part was read.
    @Test
    void aListThatNeverEndsIsRefusedAndNeverTakenForWhole() {
        pages.add(new PullRequestPage(List.of(row(9, "fix", "uc", "main")), "again"));

        assertThatThrownBy(() -> lookup.all(FORGE, UPSTREAM, "fix"))
                .isInstanceOf(PlaceUnreadable.class)
                .hasMessageContaining("to its end");
        assertThat(asked).as("no longer than until the cursor comes back").hasSize(2);
        assertThat(closed).isEqualTo(1);
    }

    // Harm: a client pages through every other branch's pull requests as if they were its own.
    @Test
    void onePageIsReadFromItsCursorAndMayHoldNoneYetGoOn() throws Exception {
        pages.add(new PullRequestPage(List.of(row(7, "other", "uc", "main")), "3"));

        final OpenPullRequests.Page page = lookup.page(FORGE, UPSTREAM, "fix", "2");

        assertThat(page.open()).isEmpty();
        assertThat(page.cursor()).isEqualTo("3");
        assertThat(asked).containsExactly("2");
    }

    // Harm: a broken adapter has a review started at another repository.
    @Test
    void anAddressOfAnotherRepositoryIsRefused() {
        pages.add(
                new PullRequestPage(
                        List.of(
                                new PullRequestRow(
                                        "https://forge.example/uc/other/pull/9",
                                        9,
                                        "",
                                        "a".repeat(40),
                                        ReviewFacts.State.OPEN,
                                        opening("fix", "uc", "main"))),
                        null));

        assertThatThrownBy(() -> lookup.all(FORGE, UPSTREAM, "fix"))
                .isInstanceOf(PlaceUnreadable.class)
                .hasMessageContaining("another repository");
    }

    private static PullRequestRow row(
            final long number,
            final @Nullable String branch,
            final @Nullable String owner,
            final @Nullable String target) {
        return new PullRequestRow(
                "https://forge.example/uc/shop/pull/" + number,
                number,
                "Change " + number,
                "a".repeat(40),
                ReviewFacts.State.OPEN,
                opening(branch, owner, target));
    }

    private static PullRequestOpening opening(
            final @Nullable String branch,
            final @Nullable String owner,
            final @Nullable String target) {
        return new PullRequestOpening("octocat", "1", branch, owner, target, null);
    }
}
