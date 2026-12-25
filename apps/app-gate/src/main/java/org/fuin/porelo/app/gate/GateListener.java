package org.fuin.porelo.app.gate;

import java.io.IOException;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.time.Duration;
import java.util.List;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.supervisor.HeldPorts;
import org.fuin.porelo.supervisor.PortRelay;
import org.fuin.porelo.supervisor.SameAccount;
import org.fuin.porelo.supervisor.SupervisorException;

/**
 * Takes a gate's connections on its port and carries each to the gate's server, which listens
 * inside the same program on a port of its own: the JDK's HTTP server cannot listen on a port that
 * is held for the task ({@link HeldPorts}).
 *
 * <p>The port of its own is on loopback too, so any account reaches it; there, as here, the gate's
 * token is what admits. That another account is refused here keeps it from trying at the port the
 * task's firewall names.
 *
 * <p>Closed before that server, so nothing is carried to its port once that is let go.
 */
final class GateListener implements AutoCloseable {

    /** How many connections may wait to be accepted. */
    private static final int WAITING = 64;

    private final PortRelay relay;

    private final int port;

    private final Thread taking;

    private GateListener(final PortRelay relay, final int port) {
        this.relay = relay;
        this.port = port;
        this.taking =
                Thread.ofPlatform().name("porelo-gate-listener").daemon(true).unstarted(relay);
    }

    /**
     * Binds the gate's port; nothing is taken before {@link #start()}.
     *
     * @param address The gate's address on loopback; port zero picks a free one.
     * @param server The port of the gate's server on loopback.
     * @param err Where a refused connection is said.
     * @return The listener.
     * @throws GateException When the port is another program's.
     */
    static GateListener open(
            final InetSocketAddress address, final int server, final PrintWriter err) {
        try {
            // Every account of the machine reaches loopback; the task's network is this account's.
            final SameAccount admission =
                    SameAccount.ofThisProcess(
                            uid -> {
                                err.println(
                                        "porelo: refused a connection of another account, uid "
                                                + uid);
                                err.flush();
                            });
            final ServerSocketChannel listener = HeldPorts.listener(address, WAITING);
            return new GateListener(
                    new PortRelay(
                            listener,
                            List.of(new InetSocketAddress(address.getAddress(), server)),
                            admission),
                    ((InetSocketAddress) listener.getLocalAddress()).getPort());
        } catch (IOException | SupervisorException ex) {
            throw new GateException("Cannot listen on " + address, ex);
        }
    }

    /** Starts taking connections. */
    void start() {
        taking.start();
    }

    /** The port it listens on. */
    int port() {
        return port;
    }

    /**
     * Waits while it takes connections.
     *
     * @param limit How long at most; zero for as long as it does.
     * @return Whether it ended by itself.
     * @throws InterruptedException When the wait is interrupted.
     */
    boolean endedWithin(final Duration limit) throws InterruptedException {
        taking.join(limit.toMillis());
        return !taking.isAlive();
    }

    /** Takes no further connection and ends those it carries. */
    @Override
    public void close() {
        relay.close();
    }
}
