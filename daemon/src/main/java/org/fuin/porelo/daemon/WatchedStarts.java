package org.fuin.porelo.daemon;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import org.fuin.porelo.contracts.daemon.taskcontrol.RunningStart;

/**
 * Keeps one watcher from being sent every step of a start that goes fast: a start's change is held
 * back while its last one is younger than a second. One that begins, fails or goes is not. The time
 * left alone is a change every ten seconds, so that a list does not move with the clock.
 */
final class WatchedStarts {

    private static final long APART = Duration.ofSeconds(1).toNanos();

    /** How many seconds less are left before that alone is sent. */
    private static final long LEFT_APART = 10;

    private record Sent(RunningStart row, long at) {}

    private final LongSupplier nanos;

    private Map<String, Sent> sent = new HashMap<>();

    /**
     * Constructor.
     *
     * @param nanos A clock that never goes back, in nanoseconds.
     */
    WatchedStarts(final LongSupplier nanos) {
        this.nanos = nanos;
    }

    /**
     * Returns the starts to send now.
     *
     * @param rows The starts as they are.
     * @return Them, each whose change is held back as it was sent last.
     */
    List<RunningStart> due(final List<RunningStart> rows) {
        final long now = nanos.getAsLong();
        final Map<String, Sent> next = new HashMap<>();
        final List<RunningStart> due = new ArrayList<>();
        for (final RunningStart row : rows) {
            final Sent last = sent.get(row.id());
            final Sent shown = last != null && held(last, row, now) ? last : new Sent(row, now);
            next.put(row.id(), shown);
            due.add(shown.row());
        }
        sent = next;
        return due;
    }

    private static boolean held(final Sent last, final RunningStart row, final long now) {
        return sameButForTheTimeLeft(last.row(), row)
                || last.row().state().equals(row.state()) && now - last.at() < APART;
    }

    private static boolean sameButForTheTimeLeft(final RunningStart last, final RunningStart row) {
        final Long before = last.secondsLeft();
        final Long now = row.secondsLeft();
        return last.toBuilder()
                        .secondsLeft(null)
                        .build()
                        .equals(row.toBuilder().secondsLeft(null).build())
                && (before == null || now == null
                        ? before == null && now == null
                        : before.equals(now) || Math.abs(before - now) < LEFT_APART && now > 0);
    }
}
