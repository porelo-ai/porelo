package org.fuin.porelo.app.gate;

import java.time.Duration;
import java.util.Objects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.contracts.daemon.gate.DecideItemDecision;
import org.fuin.porelo.contracts.daemon.gate.DecideItemRequest;
import org.fuin.porelo.contracts.daemon.gate.GateClient;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.core.process.SocketClients;
import org.fuin.porelo.gate.review.Held;
import org.fuin.porelo.gate.review.HeldState;
import org.fuin.porelo.gate.review.ReviewHolds;

/**
 * Releases an item where it is sent, in the daemon, and waits until its place answered. The daemon
 * sends what it was told itself at once, and what it finds in the store only at its next pass.
 */
public final class ReleasedDelivery {

    /** How long an item is waited for once it is being sent. */
    static final Duration SENDING = Duration.ofSeconds(90);

    /** How long an item is waited for that no pass took up. */
    static final Duration TAKEN_UP = Duration.ofSeconds(15);

    private static final Duration STEP = Duration.ofMillis(200);

    /** Tells the daemon of a release. */
    @FunctionalInterface
    public interface Daemon {

        /**
         * Releases an item.
         *
         * @param held The item as it was shown.
         * @return Whether a daemon was there to be told; it then took the release or refused it.
         */
        boolean release(Held held);

        /**
         * Returns this machine's daemon.
         *
         * @param context The machine.
         * @return It.
         */
        static Daemon of(final PoreloContext context) {
            return held -> {
                final Duration call = context.limits().call();
                try (HttpClient client =
                        SocketClients.of(
                                new HttpClient.Settings(
                                        context.paths().daemonSocket(), call, null))) {
                    try {
                        client.connect();
                    } catch (final CallFailedException ex) {
                        return false;
                    }
                    new GateClient(client)
                            .decideItem(
                                    new DecideItemRequest(
                                            held.task(),
                                            held.id(),
                                            held.digest(),
                                            DecideItemDecision.RELEASE),
                                    Limits.within(call));
                    return true;
                } catch (final CallFailedException ex) {
                    throw new IllegalStateException(
                            "porelod did not say whether it took the release; 'porelo gate held'"
                                    + " shows whether the item still waits",
                            ex);
                }
            };
        }
    }

    /** Waits a moment. */
    @FunctionalInterface
    public interface Pause {

        /**
         * Waits.
         *
         * @param time How long.
         */
        void of(Duration time);
    }

    private final ReviewHolds holds;

    private final Pause pause;

    /**
     * Constructor.
     *
     * @param holds The held items.
     * @param pause Waits between two looks.
     */
    ReleasedDelivery(final ReviewHolds holds, final Pause pause) {
        this.holds = Objects.requireNonNull(holds, "holds");
        this.pause = Objects.requireNonNull(pause, "pause");
    }

    /**
     * Waits until a released item's place answered, or no longer.
     *
     * @param task The task's container name.
     * @param id The item's id.
     * @return The item as it stands then: still released or being sent when nothing was answered in
     *     time.
     */
    Held awaited(final String task, final String id) {
        Duration waited = Duration.ZERO;
        while (true) {
            final Held now =
                    holds.find(task, id)
                            .orElseThrow(() -> new IllegalStateException("no held item " + id));
            final Duration most =
                    switch (now.state()) {
                        case RELEASED -> TAKEN_UP;
                        case SENDING -> SENDING;
                        default -> Duration.ZERO;
                    };
            if (waited.compareTo(most) >= 0) {
                return now;
            }
            pause.of(STEP);
            waited = waited.plus(STEP);
        }
    }

    /** Waits on this thread; an interrupt ends the wait for good. */
    static void sleep(final Duration time) {
        try {
            Thread.sleep(time);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while the comment was being sent", ex);
        }
    }

    /**
     * Whether an item is still on its way: nothing said yet that it arrived or did not.
     *
     * @param held The item.
     * @return Whether it is.
     */
    static boolean underway(final Held held) {
        return held.state() == HeldState.RELEASED
                || held.state() == HeldState.SENDING
                || held.state() == HeldState.RETRY;
    }
}
