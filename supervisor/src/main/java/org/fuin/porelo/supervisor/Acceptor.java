package org.fuin.porelo.supervisor;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * Takes a listener's connections and gives each one of this account a place.
 *
 * <p>All that wait are taken together and looked up in one reading, and those of another account
 * are closed unread before any of the others waits for a place. So another account's connections
 * never have one, and they delay the rest by no more than that reading.
 *
 * <p>Whoever reaches a listener on a socket file was let in by the file's directory; no owner is
 * looked up there.
 */
final class Acceptor implements AutoCloseable {

    /** Tells which connections are this account's. */
    @FunctionalInterface
    interface Accounts {

        /**
         * Looks up who opened each connection, all of them together.
         *
         * @param peers Their far addresses.
         * @param here The address they arrived at.
         * @return Those of this account; one that cannot be told is not among them.
         */
        Set<InetSocketAddress> admitted(Set<InetSocketAddress> peers, InetSocketAddress here);
    }

    /** How many accepts in a row may fail before this gives up. */
    static final int MAX_FAILURES = 10;

    private static final Duration BACK_OFF = Duration.ofMillis(100);

    private final ServerSocketChannel listener;

    private final Accounts accounts;

    private final int together;

    private final Semaphore places;

    private final Duration look;

    /** Those taken that have no place yet, so that an end closes them. */
    private final Set<SocketChannel> waiting = ConcurrentHashMap.newKeySet();

    private volatile boolean running = true;

    /**
     * Constructor.
     *
     * @param listener The bound listener, which this closes.
     * @param accounts Whose connections are served, for a listener on a port.
     * @param together How many connections are taken at most before their owners are looked up.
     * @param places One is taken for each connection served, and given back by whoever serves it.
     * @param look How long it waits for a place at most before it looks at an end again.
     */
    Acceptor(
            ServerSocketChannel listener,
            Accounts accounts,
            int together,
            Semaphore places,
            Duration look) {
        this.listener = listener;
        this.accounts = accounts;
        this.together = together;
        this.places = places;
        this.look = look;
    }

    /**
     * Accepts until it is closed, or until accepting keeps failing.
     *
     * @param served Is given each connection that has a place, and closes it.
     * @throws InterruptedException When the wait is interrupted.
     */
    void accept(Consumer<SocketChannel> served) throws InterruptedException {
        int failed = 0;
        while (running) {
            final List<SocketChannel> taken = new ArrayList<>();
            try {
                take(taken);
            } catch (IOException ex) {
                if (taken.isEmpty()) {
                    failed++;
                    if (!running || failed >= MAX_FAILURES) {
                        return;
                    }
                    Thread.sleep(BACK_OFF.multipliedBy(failed));
                    continue;
                }
                // Those that were taken are served; the next round shows whether it goes on.
            }
            failed = 0;
            for (final SocketChannel client : ofThisAccount(taken)) {
                if (!place()) {
                    return;
                }
                served.accept(client);
                waiting.remove(client);
            }
        }
    }

    /** Waits for one connection and takes with it those that wait already. */
    private void take(List<SocketChannel> taken) throws IOException {
        listener.configureBlocking(true);
        @Nullable SocketChannel next = listener.accept();
        while (next != null) {
            taken.add(next);
            waiting.add(next);
            if (!running) {
                // Its end may have closed the others before this one was among them.
                end(next);
                return;
            }
            if (taken.size() == together) {
                return;
            }
            if (taken.size() == 1) {
                listener.configureBlocking(false);
            }
            next = listener.accept();
        }
    }

    /** Closes every connection of another account, unread, and returns the others. */
    private List<SocketChannel> ofThisAccount(List<SocketChannel> taken) {
        final SocketAddress here = here();
        if (here instanceof UnixDomainSocketAddress) {
            return taken;
        }
        final Set<InetSocketAddress> from = new HashSet<>();
        for (final SocketChannel client : taken) {
            final InetSocketAddress peer = peer(client);
            if (peer != null) {
                from.add(peer);
            }
        }
        final Set<InetSocketAddress> own =
                here instanceof InetSocketAddress port ? accounts.admitted(from, port) : Set.of();
        final List<SocketChannel> admitted = new ArrayList<>();
        for (final SocketChannel client : taken) {
            final InetSocketAddress peer = peer(client);
            if (peer != null && own.contains(peer)) {
                admitted.add(client);
            } else {
                end(client);
            }
        }
        return admitted;
    }

    private @Nullable SocketAddress here() {
        try {
            return listener.getLocalAddress();
        } catch (IOException ex) {
            // The listener is closed.
            return null;
        }
    }

    private static @Nullable InetSocketAddress peer(SocketChannel client) {
        try {
            final SocketAddress remote = client.getRemoteAddress();
            return remote instanceof InetSocketAddress address ? address : null;
        } catch (IOException ex) {
            return null;
        }
    }

    /** Waits for a free place, and returns {@code false} once this is closed. */
    private boolean place() throws InterruptedException {
        while (running) {
            if (places.tryAcquire(look.toNanos(), TimeUnit.NANOSECONDS)) {
                return true;
            }
        }
        return false;
    }

    private void end(SocketChannel client) {
        waiting.remove(client);
        quietly(client);
    }

    /**
     * Closes a connection, whatever becomes of it.
     *
     * @param client The connection.
     */
    static void quietly(SocketChannel client) {
        try {
            client.close();
        } catch (IOException ex) {
            // Already gone.
        }
    }

    /** Accepts nothing more and closes what has no place yet. */
    @Override
    public void close() {
        running = false;
        try {
            listener.close();
        } catch (IOException ex) {
            // Nothing useful to do while shutting down.
        }
        waiting.forEach(Acceptor::quietly);
    }
}
