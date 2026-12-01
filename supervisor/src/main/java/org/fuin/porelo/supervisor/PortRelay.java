package org.fuin.porelo.supervisor;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Carries connections one way: from a listener it was handed to a fixed address, and nowhere else.
 *
 * <p>Both halves of a task's forwarded port are one of these. On the host the listener is a port on
 * loopback and the address is a socket file in an owner-only directory; in the task's network
 * namespace the listener is that socket file and the address is the task's own port on its
 * loopback. Nothing listens in the task's namespace, so nothing in the task can open a connection
 * that this carries: every connection starts at the host's loopback and ends at the task's port.
 *
 * <p>It resolves no names and reads none of what it carries.
 */
public final class PortRelay implements Runnable, AutoCloseable {

    /** The only permissions the directory of the socket file may carry. */
    private static final Set<PosixFilePermission> OWNER_ONLY =
            Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE);

    /**
     * How many connections one relay carries at once; one more is closed as it arrives. A page
     * opens a handful, so this bounds a loop that opens connections without ending them.
     */
    static final int MAX_CONNECTIONS = 64;

    /** How many accepts in a row may fail before the relay gives up. */
    static final int MAX_FAILED_ACCEPTS = 10;

    /** How long the relay waits after a failed accept, times the failures in a row. */
    private static final java.time.Duration BACK_OFF = java.time.Duration.ofMillis(100);

    private final ServerSocketChannel server;

    private final List<SocketAddress> upstream;

    private final java.util.concurrent.Semaphore slots;

    /** Every connection open now, both ends, so that a close ends them too. */
    private final Set<SocketChannel> open = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private volatile boolean running = true;

    /**
     * Constructor.
     *
     * @param server The bound listener, which the relay closes.
     * @param upstream Where each connection is carried, tried in this order until one answers.
     */
    public PortRelay(ServerSocketChannel server, List<? extends SocketAddress> upstream) {
        this(server, upstream, MAX_CONNECTIONS);
    }

    /**
     * Constructor with a bound on the connections carried at once.
     *
     * @param server The bound listener, which the relay closes.
     * @param upstream Where each connection is carried, tried in this order until one answers.
     * @param connections How many connections it carries at once.
     */
    PortRelay(ServerSocketChannel server, List<? extends SocketAddress> upstream, int connections) {
        if (upstream.isEmpty()) {
            throw new IllegalArgumentException("A relay needs somewhere to carry connections");
        }
        if (connections < 1) {
            throw new IllegalArgumentException("A relay carries at least one connection");
        }
        this.server = server;
        this.upstream = List.copyOf(upstream);
        this.slots = new java.util.concurrent.Semaphore(connections);
    }

    /**
     * Returns the addresses of one port on loopback, IPv4 first.
     *
     * @param port The port.
     * @return {@code 127.0.0.1} and {@code ::1} on that port.
     */
    public static List<SocketAddress> loopback(int port) {
        return List.of(
                new InetSocketAddress(java.net.InetAddress.ofLiteral("127.0.0.1"), port),
                new InetSocketAddress(java.net.InetAddress.ofLiteral("::1"), port));
    }

    /**
     * Binds a socket file in a directory only its owner can enter.
     *
     * <p>Whoever can connect to the socket reaches the task's port through it, so the directory is
     * checked rather than trusted: one the group or others can enter, one that is a link, or one
     * this user does not own is refused, and so is a file already at the socket's path.
     *
     * @param socket Where to bind the socket file.
     * @return The bound listener.
     * @throws SupervisorException If the directory is not owner-only, or the socket cannot be
     *     bound.
     */
    public static ServerSocketChannel ownerOnly(Path socket) {
        final Path directory = socket.toAbsolutePath().getParent();
        if (directory == null || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new SupervisorException("The socket's directory " + directory + " is missing");
        }
        try {
            final Set<PosixFilePermission> mode =
                    Files.getPosixFilePermissions(directory, LinkOption.NOFOLLOW_LINKS);
            final String owner = Files.getOwner(directory, LinkOption.NOFOLLOW_LINKS).getName();
            if (!OWNER_ONLY.equals(mode) || !owner.equals(System.getProperty("user.name"))) {
                throw new SupervisorException(
                        "The socket's directory "
                                + directory
                                + " is not this user's alone (owner "
                                + owner
                                + ", mode "
                                + java.nio.file.attribute.PosixFilePermissions.toString(mode)
                                + "), and whoever enters it reaches the task's port");
            }
            if (Files.exists(socket, LinkOption.NOFOLLOW_LINKS)) {
                throw new SupervisorException("Something is already at " + socket);
            }
            final ServerSocketChannel listener =
                    ServerSocketChannel.open(StandardProtocolFamily.UNIX);
            try {
                listener.bind(UnixDomainSocketAddress.of(socket));
                return listener;
            } catch (IOException ex) {
                listener.close();
                throw ex;
            }
        } catch (IOException | UnsupportedOperationException ex) {
            throw new SupervisorException("Could not bind the relay to " + socket, ex);
        }
    }

    /**
     * Returns where the relay listens.
     *
     * @return The bound address.
     */
    public SocketAddress address() {
        try {
            final SocketAddress bound = server.getLocalAddress();
            if (bound == null) {
                throw new SupervisorException("The relay is not bound");
            }
            return bound;
        } catch (IOException ex) {
            throw new SupervisorException("The relay's address cannot be read", ex);
        }
    }

    @Override
    public void run() {
        int failed = 0;
        while (running) {
            final SocketChannel client;
            try {
                client = server.accept();
                failed = 0;
            } catch (IOException ex) {
                if (!running || !server.isOpen()) {
                    return;
                }
                // A failure that repeats (no file descriptors left, say) would otherwise spin a
                // core: wait a little longer each time, and give up once it keeps failing.
                failed++;
                if (failed >= MAX_FAILED_ACCEPTS || !pause(BACK_OFF.multipliedBy(failed))) {
                    close();
                    return;
                }
                continue;
            }
            if (!slots.tryAcquire()) {
                // As many as it carries are open: this one ends at once, as a refused one would.
                quietly(client);
                continue;
            }
            // One virtual thread per connection: a page opens several, and a slow answer on one
            // must not stall the next.
            Thread.ofVirtual().start(() -> relay(client));
        }
    }

    private static boolean pause(java.time.Duration wait) {
        try {
            Thread.sleep(wait);
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void relay(SocketChannel client) {
        open.add(client);
        try {
            if (!running) {
                return;
            }
            try (SocketChannel to = connected()) {
                open.add(to);
                try {
                    if (!running) {
                        return;
                    }
                    final Thread back =
                            Thread.ofVirtual().start(() -> SocketRelay.pump(to, client));
                    SocketRelay.pump(client, to);
                    back.join();
                } finally {
                    open.remove(to);
                }
            }
        } catch (IOException ex) {
            // Nothing answers there: the connection ends, as a refused one would.
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            open.remove(client);
            quietly(client);
            slots.release();
        }
    }

    private static void quietly(SocketChannel channel) {
        try {
            channel.close();
        } catch (IOException ex) {
            // Already gone.
        }
    }

    /**
     * Connects to the first address that answers.
     *
     * @return The connection.
     * @throws IOException If none answers.
     */
    private SocketChannel connected() throws IOException {
        @Nullable IOException last = null;
        for (final SocketAddress address : upstream) {
            final SocketChannel channel =
                    SocketChannel.open(
                            address instanceof UnixDomainSocketAddress
                                    ? StandardProtocolFamily.UNIX
                                    : ((InetSocketAddress) address).getAddress()
                                                    instanceof java.net.Inet6Address
                                            ? StandardProtocolFamily.INET6
                                            : StandardProtocolFamily.INET);
            try {
                channel.connect(address);
                return channel;
            } catch (IOException ex) {
                channel.close();
                if (last != null) {
                    ex.addSuppressed(last);
                }
                last = ex;
            }
        }
        throw last == null ? new IOException("Nothing to connect to") : last;
    }

    /**
     * Stops listening and ends every connection it carries, so that nothing reaches the task's port
     * through it once it is closed.
     */
    @Override
    public void close() {
        running = false;
        try {
            server.close();
        } catch (IOException ex) {
            // Nothing useful to do while shutting down.
        }
        // A connection that comes in while this runs sees running false and ends itself.
        open.forEach(PortRelay::quietly);
    }
}
