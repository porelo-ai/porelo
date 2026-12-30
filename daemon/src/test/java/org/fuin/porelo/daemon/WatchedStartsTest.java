package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.contracts.daemon.taskcontrol.RunningStart;
import org.junit.jupiter.api.Test;

/** Tests for {@link WatchedStarts}. */
class WatchedStartsTest {

    private long nanos;

    private final WatchedStarts watched = new WatchedStarts(() -> nanos);

    // Harm: a start that fetches many repositories floods every open window.
    @Test
    void aStartsChangeIsSentAtMostOnceASecondAndItsLastOneIsNotLost() {
        assertThat(watched.due(List.of(row("a", "STARTING", 0.1)))).hasSize(1);

        after(300);
        assertThat(watched.due(List.of(row("a", "STARTING", 0.2))))
                .containsExactly(row("a", "STARTING", 0.1));
        after(700);
        assertThat(watched.due(List.of(row("a", "STARTING", 0.3))))
                .containsExactly(row("a", "STARTING", 0.3));
        after(100);
        assertThat(watched.due(List.of(row("a", "STARTING", 0.4))))
                .containsExactly(row("a", "STARTING", 0.3));
    }

    // Harm: the window shows a start going on that has failed or gone.
    @Test
    void aBeginAFailureAndAGoingAreSentAtOnce() {
        watched.due(List.of(row("a", "STARTING", 0.1)));

        assertThat(watched.due(List.of(row("a", "FAILED", 0.1), row("b", "STARTING", 0))))
                .containsExactly(row("a", "FAILED", 0.1), row("b", "STARTING", 0));
        assertThat(watched.due(List.of(row("b", "STARTING", 0)))).hasSize(1);
    }

    // Harm: an open window is redrawn every second of a start by the clock alone.
    @Test
    void theTimeLeftAloneIsSentEveryTenSeconds() {
        watched.due(List.of(left(60)));

        after(9_000);
        assertThat(watched.due(List.of(left(51)))).containsExactly(left(60));
        after(1_000);
        assertThat(watched.due(List.of(left(50)))).containsExactly(left(50));
    }

    private static RunningStart left(final long seconds) {
        return row("a", "STARTING", 0.1).toBuilder().secondsLeft(seconds).build();
    }

    private void after(final long millis) {
        nanos += TimeUnit.MILLISECONDS.toNanos(millis);
    }

    static RunningStart row(final String id, final String state, final double progress) {
        return RunningStart.builder()
                .id(id)
                .project("uc")
                .task("t1")
                .display("t1")
                .agent("")
                .mode("SHELL")
                .callerKey("")
                .startedAt("2026-11-12T10:00:00Z")
                .state(state)
                .progress(progress)
                .build();
    }
}
