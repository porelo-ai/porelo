package org.fuin.porelo.containers;

import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.fuin.porelo.supervisor.Deadlines;
import org.jspecify.annotations.Nullable;

/**
 * Joins the two halves of each connection, in whichever order they come. The first of a key stands;
 * what does not fit it is closed.
 */
final class Halves {

    /** How many wait for their other half at once. */
    static final int MOST = 256;

    private final Deadlines deadlines;

    private final Duration patience;

    private final Consumer<SocketChannel> close;

    private final Map<String, Waiting> waiting = new HashMap<>();

    /** The keys of the connections that are joined and at work. */
    private final Set<String> joined = new HashSet<>();

    private record Waiting(Half half, Deadlines.Deadline deadline) {}

    /**
     * Constructor.
     *
     * @param deadlines Ends a half that stays alone.
     * @param patience How long it waits.
     * @param close Closes a half that is not joined.
     */
    Halves(
            final Deadlines deadlines,
            final Duration patience,
            final Consumer<SocketChannel> close) {
        this.deadlines = deadlines;
        this.patience = patience;
        this.close = close;
    }

    /**
     * Takes a half over, whose head is answered.
     *
     * @return The connection when it is the second one, whose key is given back with {@link
     *     #ended}, or {@code null} when it waits or was closed.
     */
    @Nullable Connection arrived(final Half half) {
        synchronized (this) {
            final Waiting first = waiting.get(half.key());
            if (first == null) {
                if (waiting.size() < MOST && !joined.contains(half.key())) {
                    waiting.put(
                            half.key(),
                            new Waiting(half, deadlines.watch(patience, () -> alone(half))));
                    return null;
                }
            } else if (fits(first.half(), half)) {
                waiting.remove(half.key());
                first.deadline().close();
                joined.add(half.key());
                return half.up()
                        ? Connection.joined(half, first.half())
                        : Connection.joined(first.half(), half);
            }
        }
        close.accept(half.channel());
        return null;
    }

    private static boolean fits(final Half first, final Half second) {
        return first.up() != second.up() && first.target().equals(second.target());
    }

    private void alone(final Half half) {
        synchronized (this) {
            final Waiting there = waiting.get(half.key());
            if (there == null || there.half() != half) {
                return;
            }
            waiting.remove(half.key());
        }
        close.accept(half.channel());
    }

    /** Gives a key back once its connection has ended. */
    synchronized void ended(final String key) {
        joined.remove(key);
    }
}
