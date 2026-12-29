package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Which task {@code porelo review} starts, and at which pull request. */
class CheckoutReviewTest {

    private static final String SEVEN = "https://forge.example/uc/shop/pull/7";

    private static final String EIGHT = "https://forge.example/uc/shop/pull/8";

    private final Machine machine = new Machine();

    private final List<OpenPullRequests.Open> offered = new ArrayList<>();

    private int choice = -1;

    // Harm: the person has to look up the address, or reviews another branch's pull request.
    @Test
    void withoutAnAddressTheOneOpenFromTheCheckoutsBranchIsReviewed() {
        final ReviewerStarts.Review review = chosen(null, false);

        assertThat(review.pullRequest()).isEqualTo(SEVEN);
        assertThat(review.task()).isEqualTo("review-7");
        assertThat(review.rights())
                .containsExactlyInAnyOrder(Right.REPLY, Right.OPEN_THREADS, Right.PUSH);
        assertThat(review.online()).isFalse();
        assertThat(machine.asked).containsExactly("fix/login");
    }

    // Harm: one of two pull requests is reviewed without a word of the other.
    @Test
    void ofSeveralOpenFromTheBranchTheOneChosenIsReviewedAndNoneIsGuessed() {
        machine.machineOpen = List.of(open(EIGHT, 8), open(SEVEN, 7));

        final CheckoutReview.Refused none = refused(null, false);
        assertThat(none.exit()).isEqualTo(64);
        assertThat(none).hasMessage("name the one to review; run 'porelo review <address>'");
        assertThat(offered).as("both offered").hasSize(2);

        choice = 1;
        assertThat(chosen(null, false).pullRequest()).as("the second").isEqualTo(SEVEN);
        offered.clear();
        assertThat(chosen(EIGHT, false).pullRequest()).as("an address").isEqualTo(EIGHT);
        assertThat(offered).as("nothing asked at an address").isEmpty();
    }

    // Harm: an address given is passed over for the branch's.
    @Test
    void anAddressGivenIsTakenAndTheForgeNotAskedForABranch() {
        assertThat(chosen(EIGHT, false).pullRequest()).isEqualTo(EIGHT);
        assertThat(machine.asked).isEmpty();
    }

    // Harm: an online review pushes code nobody looked at to somebody's pull request.
    @Test
    void anOnlineReviewMayChangeNoCode() {
        final ReviewerStarts.Review review = chosen(null, true);

        assertThat(review.rights()).containsExactlyInAnyOrder(Right.REPLY, Right.OPEN_THREADS);
        assertThat(review.online()).isTrue();
    }

    @Test
    void aBranchWithoutAPullRequestIsRefusedByItsName() {
        machine.branch = "fix/other";

        final CheckoutReview.Refused refused = refused(null, false);

        assertThat(refused).hasMessageContaining("fix/other");
        assertThat(refused.exit()).isEqualTo(69);
    }

    @Test
    void outsideACheckoutOnNoBranchAndAtNoAddressNothingIsStarted() {
        assertThat(refused("shop#7", false)).hasMessageContaining("https address");
        machine.branch = null;
        assertThat(refused(null, false)).hasMessageContaining("address");
        machine.top = null;
        assertThat(refused(SEVEN, false)).hasMessageContaining("checkout");
    }

    // Harm: the second review knows nothing of the first, and its undecided comments stay.
    @Test
    void aSecondReviewRunsTheSameTaskAgainWithWhatItHas() {
        task("look", SEVEN, GUARDED, SecurityClass.GUARDED, false);

        final ReviewerStarts.Review review = chosen(null, false);

        assertThat(review.task()).isEqualTo("look");
        assertThat(review.rights()).isNull();
        assertThat(review.online()).isFalse();
    }

    // Harm: the same pull request, its port written out, gets a second reviewer beside the first.
    @Test
    void anAddressWithItsPortWrittenOutIsTheSamePullRequest() {
        task(
                "look",
                "https://forge.example:443/UC/shop/pull/7",
                GUARDED,
                SecurityClass.GUARDED,
                false);

        final ReviewerStarts.Review review = chosen(SEVEN, false);

        assertThat(review.task()).isEqualTo("look");
        assertThat(review.pullRequest())
                .as("named as the task recorded it, or its start is refused")
                .isEqualTo("https://forge.example:443/UC/shop/pull/7");

        machine.tasks.clear();
        task(
                "tls",
                "https://forge.example:8443/uc/shop/pull/7",
                GUARDED,
                SecurityClass.GUARDED,
                false);
        assertThat(chosen(SEVEN, false).task()).as("another port").isEqualTo("review-7");
    }

    // Harm: a task with other rights, or at another pull request, is taken for the reviewer.
    @Test
    void onlyATaskAReviewStartedAtThisPullRequestIsRunAgain() {
        task("other", EIGHT, GUARDED, SecurityClass.GUARDED, false);
        task(
                "resolves",
                SEVEN,
                Set.of(Right.REPLY, Right.OPEN_THREADS, Right.PUSH, Right.RESOLVE_THREADS),
                SecurityClass.GUARDED,
                false);
        task("unknown", SEVEN, GUARDED, null, false);
        task("mixed", SEVEN, GUARDED, SecurityClass.ONLINE, false);
        machine.places.put(
                "porelo-default_own", RunPlace.atPullRequest(TaskParts.ownWork(), "own", SEVEN));
        machine.tasks.add(
                new TaskTarget.CheckoutTask("default", "shop", "own", "porelo-default_own", false));

        final ReviewerStarts.Review review = chosen(null, false);

        assertThat(review.task()).isEqualTo("review-7");
        assertThat(review.rights()).isNotNull();
    }

    // Harm: a review that is done is taken for one that runs, since its container stays up, and no
    // second one can be had. The start itself refuses a run still going.
    @Test
    void aReviewWhoseContainerIsUpIsRunAgainAsTheSameTask() {
        task("look", SEVEN, GUARDED, SecurityClass.GUARDED, true);

        assertThat(chosen(null, false).task()).isEqualTo("look");
        assertThat(chosen(null, false).rights()).isNull();
    }

    // Harm: a token typed in the address stands on the terminal and in its log.
    @Test
    void anAddressThatIsRefusedIsNeverRepeated() {
        assertThat(refused("https://me:s3cr3t@forge.example/uc/shop/pull/7?token=s3cr3t", false))
                .hasMessageContaining("https address")
                .hasMessageNotContaining("s3cr3t");
    }

    // Harm: --online is dropped without a word, or a task that may push goes online.
    @Test
    void onlineAtAGuardedReviewIsRefusedAndAnOnlineOneGoesOn() {
        task("look", SEVEN, GUARDED, SecurityClass.GUARDED, false);
        assertThat(refused(null, true)).hasMessageContaining("guarded");

        machine.tasks.clear();
        task("quick", SEVEN, Set.of(Right.REPLY, Right.OPEN_THREADS), SecurityClass.ONLINE, false);
        assertThat(chosen(null, true).task()).isEqualTo("quick");
        assertThat(chosen(null, true).online()).isFalse();
    }

    @Test
    void severalReviewsOfOnePullRequestAreNamedAndNoneIsGuessed() {
        task("one", SEVEN, GUARDED, SecurityClass.GUARDED, false);
        task("two", SEVEN, GUARDED, SecurityClass.GUARDED, false);

        assertThat(refused(null, false)).hasMessageContaining("one, two");
    }

    @Test
    void aNameAnotherTaskHasGivesWayToTheNextOne() {
        machine.names.addAll(Set.of("review-7", "review-7-2"));

        assertThat(chosen(null, false).task()).isEqualTo("review-7-3");
    }

    private static final Set<Right> GUARDED = Set.of(Right.REPLY, Right.OPEN_THREADS, Right.PUSH);

    private ReviewerStarts.Review chosen(final @Nullable String address, final boolean online) {
        return new CheckoutReview(machine)
                .chosen(
                        Path.of("/here"),
                        address,
                        online,
                        null,
                        null,
                        (branch, open) -> {
                            offered.addAll(open);
                            return choice < 0 ? null : open.get(choice);
                        });
    }

    private CheckoutReview.Refused refused(final @Nullable String address, final boolean online) {
        final CheckoutReview.Refused refused =
                catchThrowableOfType(CheckoutReview.Refused.class, () -> chosen(address, online));
        assertThat(refused).isNotNull();
        return refused;
    }

    private void task(
            final String name,
            final String pullRequest,
            final Set<Right> rights,
            final @Nullable SecurityClass securityClass,
            final boolean running) {
        final String container = "porelo-default_" + name;
        machine.tasks.add(new TaskTarget.CheckoutTask("default", "shop", name, container, running));
        machine.places.put(
                container,
                RunPlace.atPullRequest(TaskParts.anothersWork(rights), name, pullRequest));
        if (securityClass != null) {
            machine.classes.put(container, securityClass);
        }
    }

    private static OpenPullRequests.Open open(final String url, final long number) {
        return new OpenPullRequests.Open(
                org.fuin.porelo.gate.review.PullRequestRef.of(URI.create(url)),
                number,
                "Keep the login page",
                "main");
    }

    private static final class Machine implements CheckoutReview.Parts {

        private @Nullable Path top = Path.of("/shop");

        private @Nullable String branch = "fix/login";

        private List<OpenPullRequests.Open> machineOpen = List.of(open(SEVEN, 7));

        private final List<String> asked = new ArrayList<>();

        private final List<TaskTarget.CheckoutTask> tasks = new ArrayList<>();

        private final Map<String, RunPlace> places = new HashMap<>();

        private final Map<String, SecurityClass> classes = new HashMap<>();

        private final Set<String> names = new HashSet<>();

        @Override
        public @Nullable Path top(final Path here) {
            return top;
        }

        @Override
        public @Nullable String branch(final Path at) {
            return branch;
        }

        @Override
        public List<OpenPullRequests.Open> openFrom(final Path at, final String from) {
            asked.add(from);
            if (!"fix/login".equals(from)) {
                throw new RunPlaceCheck.Refused(
                        RunPlaceCheck.Refusal.unavailable(
                                "NoPullRequest",
                                Map.of("head", from),
                                "no pull request is open from " + from));
            }
            return machineOpen;
        }

        @Override
        public List<TaskTarget.CheckoutTask> tasks(final Path at) {
            return tasks;
        }

        @Override
        public @Nullable RunPlace place(final String container) {
            return places.get(container);
        }

        @Override
        public @Nullable SecurityClass securityClass(final String container) {
            return classes.get(container);
        }

        @Override
        public @Nullable SecurityClass recordedClass(final String container) {
            throw new AssertionError("the command takes a task without a class for guarded");
        }

        @Override
        public @Nullable String id(final String container) {
            throw new AssertionError("the command's start takes the task of its name");
        }

        @Override
        public boolean taken(final String task) {
            return names.contains(task);
        }
    }
}
