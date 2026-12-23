package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.api.PullRequest;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Tests for how a task's watch opens its pull request: through the adapter's review service. */
class TaskWatchOpeningTest {

    private static final Target AT = new Target("git@forge.example:o/n.git", "", "marker");

    private static final AdapterDescription BOTH =
            AdapterDescription.of(
                    "fake",
                    List.of(),
                    AdapterDescription.Service.of(
                            ForgeContracts.REVIEW, List.of("token"), "read", "open"),
                    AdapterDescription.Service.of(
                            ForgeContracts.BUILD, List.of("token"), "read-status"));

    /** A review service that records each call, serving the functions it is given. */
    private static final class Review implements TaskWatchBuildsCommand.Opening {
        final Set<String> serving;
        final List<String> calls = new ArrayList<>();

        Review(final String... serving) {
            this.serving = Set.of(serving);
        }

        @Override
        public boolean serves(final String function) {
            return serving.contains(function);
        }

        @Override
        public PullRequest open(
                final ForgeAccess access,
                final String upstream,
                final String branch,
                final @Nullable String title) {
            calls.add(access + "|" + access.token() + "|" + upstream + "|" + branch + "|" + title);
            return new PullRequest("https://forge.example/o/n/pull/1", 1L, true);
        }
    }

    @Test
    void openingUsesTheProjectReviewServiceWithoutABuildService() {
        final Review review = new Review("read", "open");
        final var opened =
                TaskWatchBuildsCommand.openedThrough(() -> review, () -> AT, "porelo/fix");
        assertThat(opened).as("review opening is independent of the build adapter").isNotNull();
        assertThat(review.calls).as("the review service is asked once").hasSize(1);
    }

    @Test
    void anUnsupportedOpeningReadsNoCredential() {
        assertThat(
                        TaskWatchBuildsCommand.openedThrough(
                                () -> new Review("read"),
                                () -> {
                                    throw new AssertionError("a secret was read");
                                },
                                "porelo/fix"))
                .as("no unsupported write")
                .isNull();
    }

    @Test
    void theBranchIsOpenedThroughTheReviewServiceWithTheTargetsTokenAndNoTitle() {
        final Review review = new Review("read", "open");
        final int[] started = {0};

        final PullRequest opened =
                TaskWatchBuildsCommand.openedThrough(
                        BOTH,
                        () -> {
                            started[0]++;
                            return review;
                        },
                        AT,
                        "porelo/fix");

        assertThat(opened).isEqualTo(new PullRequest("https://forge.example/o/n/pull/1", 1L, true));
        assertThat(review.calls)
                .singleElement()
                .asString()
                .endsWith("|marker|git@forge.example:o/n.git|porelo/fix|null");
        assertThat(started[0]).as("the review service is started once, for this").isEqualTo(1);
    }

    @Test
    void nothingIsOpenedWhenTheAdaptersDescribeLeavesOpenOut() {
        final Review review = new Review("read", "comment");

        assertThat(TaskWatchBuildsCommand.openedThrough(BOTH, () -> review, AT, "porelo/fix"))
                .as("none, which the watch says by naming the function")
                .isNull();
        assertThat(review.calls).as("no call is made").isEmpty();
    }

    @Test
    void anAdapterWithOnlyABuildServiceOrWithoutOpenStartsNoSecondProcess() {
        final AdapterDescription buildOnly =
                AdapterDescription.of(
                        "fake",
                        List.of(),
                        AdapterDescription.Service.of(
                                ForgeContracts.BUILD, List.of("token"), "read-status"));
        final AdapterDescription withoutOpen =
                AdapterDescription.of(
                        "fake",
                        List.of(),
                        AdapterDescription.Service.of(
                                ForgeContracts.REVIEW, List.of("token"), "read"),
                        AdapterDescription.Service.of(
                                ForgeContracts.BUILD, List.of("token"), "read-status"));

        for (final AdapterDescription described : List.of(buildOnly, withoutOpen)) {
            assertThat(
                            TaskWatchBuildsCommand.openedThrough(
                                    described,
                                    () -> {
                                        throw new AssertionError("the review side was started");
                                    },
                                    AT,
                                    "porelo/fix"))
                    .isNull();
        }
    }
}
