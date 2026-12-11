package org.fuin.porelo.runtime;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * A listener of Porelo's own on this host, on a port no rule of a task opens: what a probe from
 * inside the task must not reach.
 *
 * <p>It accepts, notes where a connection came from, closes it, and reads and answers nothing. Once
 * it is {@linkplain #shownUp shown to be up}, every connection that arrives counts, whoever made
 * it: one from elsewhere on this host is not told apart from the task's, so it refuses the start
 * rather than letting it through.
 */
final class ProbeListener implements NetworkProbe.Listener {

    /** An address literal, so binding never asks a resolver. */
    private static final Pattern LITERAL = Pattern.compile("[0-9.]+|[0-9A-Fa-f:]*:[0-9A-Fa-f:.]*");

    /** How many ports are drawn before the listener gives up on a free one it may use. */
    private static final int DRAWS = 16;

    private final ServerSocket server;

    private final InetAddress reachedAt;

    private final Thread acceptor;

    private final List<String> arrivals = new CopyOnWriteArrayList<>();

    private final CountDownLatch first = new CountDownLatch(1);

    private volatile boolean counting;

    private ProbeListener(final ServerSocket server, final InetAddress reachedAt) {
        this.server = server;
        this.reachedAt = reachedAt;
        this.acceptor = new Thread(this::accept, "porelo-probe-listener");
        this.acceptor.setDaemon(true);
        this.acceptor.start();
    }

    /**
     * Opens a listener on a port the system picks, drawn again while it is one of the avoided.
     *
     * @param bind The address to bind, a literal: the gate's own.
     * @param avoided Ports a rule of the task may open, which the listener never takes.
     * @return The listener, accepting.
     * @throws IOException When the address is no literal or no port could be bound.
     */
    static ProbeListener open(final String bind, final Set<Integer> avoided) throws IOException {
        if (!LITERAL.matcher(bind).matches()) {
            throw new IOException("the gate's address " + bind + " is no address literal");
        }
        final InetAddress address = InetAddress.getByName(bind);
        final InetAddress reachedAt =
                address.isAnyLocalAddress() ? InetAddress.getLoopbackAddress() : address;
        for (int draw = 0; draw < DRAWS; draw++) {
            final ServerSocket server = new ServerSocket();
            try {
                server.bind(new InetSocketAddress(address, 0));
            } catch (IOException ex) {
                server.close();
                throw ex;
            }
            if (!avoided.contains(server.getLocalPort())) {
                return new ProbeListener(server, reachedAt);
            }
            server.close();
        }
        throw new IOException("no port outside " + avoided + " could be bound on " + bind);
    }

    /**
     * Returns the port it listens on.
     *
     * @return The port.
     */
    @Override
    public int port() {
        return server.getLocalPort();
    }

    /**
     * Proves it is up by connecting to it from this host, and starts counting arrivals after that
     * connection was accepted.
     *
     * @param patience How long the connection and its acceptance may take.
     * @return Whether it was shown to be up; a listener that was not counts nothing.
     */
    @Override
    public boolean shownUp(final Duration patience) {
        try (Socket socket = new Socket()) {
            socket.connect(
                    new InetSocketAddress(reachedAt, port()),
                    (int) Math.max(1, Math.min(Integer.MAX_VALUE, patience.toMillis())));
            if (!first.await(patience.toMillis(), TimeUnit.MILLISECONDS)) {
                return false;
            }
        } catch (IOException ex) {
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
        counting = true;
        return true;
    }

    /**
     * Returns where the connections that arrived after it was shown up came from.
     *
     * @return Their remote addresses, in the order they arrived.
     */
    @Override
    public List<String> arrivals() {
        return List.copyOf(arrivals);
    }

    private void accept() {
        while (!server.isClosed()) {
            try (Socket socket = server.accept()) {
                if (counting) {
                    arrivals.add(String.valueOf(socket.getRemoteSocketAddress()));
                }
                first.countDown();
            } catch (IOException ex) {
                if (server.isClosed()) {
                    return;
                }
            }
        }
    }

    /**
     * Returns whether it stopped listening, read off its own socket: its port, once freed, may be
     * bound by another process, so a connection to it proves nothing either way.
     *
     * @return Whether its socket is closed.
     */
    boolean isClosed() {
        return server.isClosed();
    }

    /** Stops listening; the port refuses a connection once this returns. */
    @Override
    public void close() {
        try {
            server.close();
        } catch (IOException ex) {
            // Closed as far as it can be; the acceptor ends with it.
        }
        try {
            acceptor.join(Duration.ofSeconds(1).toMillis());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
