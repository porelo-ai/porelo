package org.fuin.porelo.containers;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.util.Set;
import org.fuin.porelo.supervisor.Acceptor;
import org.jspecify.annotations.Nullable;

/**
 * One connection of a client: a single socket, or two that carry one direction each, since what
 * carries a task's connections may keep the rest of an answer once the client has ended its side of
 * the same socket.
 *
 * <p>Of two, the end of the client's bytes says nothing on whether it still reads, so it never ends
 * an answer. That the client is gone shows in a failed write, or in its end of the other socket.
 */
final class Connection {

    private final SocketChannel from;

    private final SocketChannel to;

    private final InputStream in;

    private final OutputStream out;

    /** What comes against the direction of the answer, which is nothing but its end. */
    private final @Nullable InputStream against;

    private Connection(
            final SocketChannel from,
            final InputStream in,
            final SocketChannel to,
            final @Nullable InputStream against) {
        this.from = from;
        this.in = in;
        this.to = to;
        this.out = Channels.newOutputStream(to);
        this.against = against;
    }

    /** One socket for both directions, with the reader its first bytes were read through. */
    static Connection single(final SocketChannel client, final InputStream in) {
        return new Connection(client, in, client, null);
    }

    /** Two sockets, one for the client's bytes and one for the answer. */
    static Connection joined(final Half up, final Half down) {
        return new Connection(up.channel(), up.in(), down.channel(), down.in());
    }

    InputStream in() {
        return in;
    }

    OutputStream out() {
        return out;
    }

    /** Ends the answer, once all of it is written. */
    void endOutput() throws IOException {
        to.shutdownOutput();
    }

    /** The sockets it is made of. */
    Set<SocketChannel> sockets() {
        return from == to ? Set.of(from) : Set.of(from, to);
    }

    void close() {
        Acceptor.quietly(from);
        Acceptor.quietly(to);
    }

    /**
     * Reads what the client still sends and drops it, and watches for its going away, each on a
     * thread of its own.
     *
     * @param gone Told when the client has gone away; at the latest when the connection is closed.
     * @param endMeansGone Whether a client on a single socket counts as gone once it sends no more,
     *     which there cannot be told from one that only ended its side.
     */
    void drop(final Runnable gone, final boolean endMeansGone) {
        if (against != null) {
            dropping(in, () -> {});
            dropping(against, gone);
        } else {
            dropping(in, endMeansGone ? gone : () -> {});
        }
    }

    /**
     * Watches for the client's going away while its bytes are read elsewhere.
     *
     * @param gone Told when it is seen, which on a single socket it never is.
     */
    void watch(final Runnable gone) {
        if (against != null) {
            dropping(against, gone);
        }
    }

    private static void dropping(final InputStream from, final Runnable ended) {
        Thread.ofPlatform()
                .name("porelo-containers-drop")
                .daemon(true)
                .start(
                        () -> {
                            final byte[] dropped = new byte[4096];
                            try {
                                while (from.read(dropped) >= 0) {
                                    // Dropped.
                                }
                            } catch (IOException ex) {
                                // Closed.
                            }
                            ended.run();
                        });
    }
}
