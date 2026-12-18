package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.model.SourceReleases;
import org.fuin.porelo.gate.GitHttpServer;
import org.fuin.porelo.gate.SubtreeRelease;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** An agent's push is answered for its upstream alone; its sources follow beside it. */
class SourcePassingTest {

    private static final Duration LONG = Duration.ofSeconds(30);

    private final List<String> calls = new CopyOnWriteArrayList<>();

    @Test
    void anEarlierGatesOpenReleaseIsTakenUp() {
        try (SourcePassing passing = passing(null, true)) {
            passing.finish(LONG);
        }

        assertThat(calls).startsWith("release", "released").containsOnly("release", "released");
    }

    @Test
    void aPushThatWentIsKeptAsWantedBeforeItIsAnsweredAndReleasedOnce() {
        try (SourcePassing passing = passing(null, true)) {
            assertThat(passing.passOn("refs/porelo/incoming/t", "c1")).isNull();
            assertThat(calls).contains("want c1");
            passing.finish(LONG);
        }

        assertThat(calls.getLast()).isEqualTo("released");
        assertThat(calls.lastIndexOf("release")).isGreaterThan(calls.indexOf("want c1"));
    }

    @Test
    void theGatesEndTriesOnceMore() throws InterruptedException {
        final CountDownLatch first = new CountDownLatch(1);
        try (SourcePassing passing =
                new SourcePassing(
                        upstream(null),
                        commit -> {},
                        commit -> true,
                        () -> {
                            calls.add("release");
                            return List.of();
                        },
                        pushes -> first.countDown())) {
            assertThat(first.await(30, TimeUnit.SECONDS)).isTrue();
            assertThat(calls).containsExactly("release");

            passing.finish(LONG);
        }

        assertThat(calls).containsExactly("release", "release");
    }

    @Test
    void whatTheUpstreamRefusedReachesNoSource() {
        try (SourcePassing passing = passing("refused", true)) {
            assertThat(passing.passOn("refs/porelo/incoming/t", "c1")).isEqualTo("refused");
            passing.finish(LONG);
        }

        assertThat(calls).doesNotContain("want c1");
    }

    @Test
    void aReleaseThatFailsOrHangsNeverHoldsThePush() throws InterruptedException {
        final CountDownLatch hangs = new CountDownLatch(1);
        final CountDownLatch reached = new CountDownLatch(1);
        try (SourcePassing passing =
                new SourcePassing(
                        upstream(null),
                        commit -> {},
                        commit -> {
                            throw new IllegalStateException("marker");
                        },
                        () -> {
                            reached.countDown();
                            try {
                                hangs.await();
                            } catch (final InterruptedException ex) {
                                calls.add("interrupted");
                            }
                            throw new IllegalStateException("marker");
                        },
                        pushes -> calls.add("released"))) {
            assertThat(reached.await(30, TimeUnit.SECONDS)).isTrue();

            assertThat(passing.passOn("refs/porelo/incoming/t", "c1")).isNull();
        }

        assertThat(calls).doesNotContain("released");
    }

    @Test
    void aPushWhoseReleaseCannotBeKeptNeverReachesTheUpstream() {
        final List<String> went = new CopyOnWriteArrayList<>();
        try (SourcePassing passing =
                new SourcePassing(
                        new GitHttpServer.Upstream() {
                            @Override
                            public void refresh() {}

                            @Override
                            public @Nullable String passOn(final String ref, final String commit) {
                                went.add(commit);
                                return null;
                            }
                        },
                        commit -> {
                            throw new IllegalStateException("marker");
                        },
                        commit -> true,
                        List::of,
                        pushes -> {})) {
            assertThat(passing.passOn("refs/porelo/incoming/t", "c1")).contains("nothing was sent");
        }

        assertThat(went).isEmpty();
    }

    @Test
    void whatCouldNotBeKeptAsWantedIsTriedAgainByTheRelease() {
        final List<String> wanted = new CopyOnWriteArrayList<>();
        final java.util.concurrent.atomic.AtomicInteger times =
                new java.util.concurrent.atomic.AtomicInteger();
        try (SourcePassing passing =
                new SourcePassing(
                        upstream(null),
                        commit -> {},
                        commit -> {
                            if (times.getAndIncrement() == 0) {
                                throw new IllegalStateException("marker");
                            }
                            wanted.add(commit);
                            return true;
                        },
                        List::of,
                        pushes -> {})) {
            assertThat(passing.passOn("refs/porelo/incoming/t", "c1")).isNull();
            passing.finish(LONG);
        }

        assertThat(wanted).containsExactly("c1");
    }

    private SourcePassing passing(final @Nullable String refused, final boolean sources) {
        return new SourcePassing(
                upstream(refused),
                commit -> calls.add("prepare " + commit),
                commit -> {
                    calls.add("want " + commit);
                    return sources;
                },
                () -> {
                    calls.add("release");
                    return List.of(
                            new SourceReleases.Push(
                                    "lib",
                                    "/srv/lib.git",
                                    "porelo/t",
                                    SubtreeRelease.State.REFUSED,
                                    "",
                                    "",
                                    "why"));
                },
                pushes -> calls.add("released"));
    }

    private static GitHttpServer.Upstream upstream(final @Nullable String refused) {
        return new GitHttpServer.Upstream() {
            @Override
            public void refresh() {}

            @Override
            public @Nullable String passOn(final String ref, final String commit) {
                return refused;
            }
        };
    }
}
