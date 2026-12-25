package org.fuin.porelo.supervisor;

import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.StandardProtocolFamily;
import java.net.StandardSocketOptions;
import java.nio.channels.Channel;
import java.nio.channels.DatagramChannel;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Ports of this host's loopback held for a task, so that no other account's program can take one
 * while what serves it is gone.
 *
 * <p>Linux lets a second socket bind a held port only when both set {@code SO_REUSEPORT} and belong
 * to the same account. Those held here set it, and {@code SO_REUSEADDR} never, which would let
 * others in. They neither listen nor read: a connection is refused while nothing else listens, and
 * a datagram is dropped.
 */
public final class HeldPorts implements AutoCloseable {

    private static final InetAddress LOOPBACK = InetAddress.ofLiteral("127.0.0.1");

    private final Map<String, Channel> held = new LinkedHashMap<>();

    /** Creates it, holding nothing yet. */
    public HeldPorts() {}

    /**
     * Takes each of the ports it does not hold yet and keeps the ones it got.
     *
     * @param tcp Ports to hold for connections.
     * @param udp Ports to hold for datagrams.
     * @return Those another program has, each with why; none when it holds them all.
     * @throws IOException When a socket cannot be made at all, which says nothing of the ports.
     */
    public synchronized List<String> take(final List<Integer> tcp, final List<Integer> udp)
            throws IOException {
        final List<String> missing = new ArrayList<>();
        for (final int port : tcp) {
            take("tcp " + port, port, HeldPorts::connections, missing);
        }
        for (final int port : udp) {
            take("udp " + port, port, HeldPorts::datagramsHeld, missing);
        }
        return List.copyOf(missing);
    }

    /** Binds one socket. */
    @FunctionalInterface
    private interface Binding {
        Channel bind(int port) throws IOException;
    }

    private void take(
            final String name, final int port, final Binding binding, final List<String> missing)
            throws IOException {
        if (held.containsKey(name)) {
            return;
        }
        try {
            held.put(name, binding.bind(port));
        } catch (BindException ex) {
            missing.add(name + " (" + ex.getMessage() + ")");
        }
    }

    private static Channel connections(final int port) throws IOException {
        final SocketChannel socket = SocketChannel.open(StandardProtocolFamily.INET);
        try {
            socket.setOption(StandardSocketOptions.SO_REUSEPORT, true);
            return socket.bind(address(port));
        } catch (IOException | RuntimeException ex) {
            socket.close();
            throw ex;
        }
    }

    private static Channel datagramsHeld(final int port) throws IOException {
        final DatagramChannel socket = datagrams(port);
        try {
            // Taking datagrams from itself alone, it takes none meant for the one that serves.
            // One that arrives between its bind and this is lost, and its sender asks again.
            return socket.connect(address(port));
        } catch (IOException | RuntimeException ex) {
            socket.close();
            throw ex;
        }
    }

    /**
     * Opens a listener on a port that may be held.
     *
     * @param address Where; port zero picks a free one.
     * @param waiting How many connections may wait to be accepted.
     * @return The listener.
     * @throws IOException When it cannot be bound, another account's program having the port.
     */
    public static ServerSocketChannel listener(final InetSocketAddress address, final int waiting)
            throws IOException {
        final ServerSocketChannel listener =
                ServerSocketChannel.open(
                        address.getAddress() instanceof java.net.Inet6Address
                                ? StandardProtocolFamily.INET6
                                : StandardProtocolFamily.INET);
        try {
            listener.setOption(StandardSocketOptions.SO_REUSEPORT, true);
            return listener.bind(address, waiting);
        } catch (IOException | RuntimeException ex) {
            listener.close();
            throw ex;
        }
    }

    /**
     * Opens a socket for the datagrams of a loopback port that may be held.
     *
     * @param port The port.
     * @return The socket.
     * @throws IOException When it cannot be bound.
     */
    public static DatagramChannel datagrams(final int port) throws IOException {
        final DatagramChannel socket = DatagramChannel.open(StandardProtocolFamily.INET);
        try {
            socket.setOption(StandardSocketOptions.SO_REUSEPORT, true);
            return socket.bind(address(port));
        } catch (IOException | RuntimeException ex) {
            socket.close();
            throw ex;
        }
    }

    private static InetSocketAddress address(final int port) {
        return new InetSocketAddress(LOOPBACK, port);
    }

    /** Lets every port go. */
    @Override
    public synchronized void close() {
        held.values()
                .forEach(
                        each -> {
                            try {
                                each.close();
                            } catch (IOException ex) {
                                // Closed either way.
                            }
                        });
        held.clear();
    }
}
