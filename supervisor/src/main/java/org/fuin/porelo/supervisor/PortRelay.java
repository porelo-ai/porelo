package org.fuin.porelo.supervisor;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ByteChannel;
import java.nio.channels.Channel;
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
 * Carries connections one way: from a listener it was handed to a fixed far side, and nowhere else.
 *
 * <p>The far side is an address, or a program started for each admitted connection ({@link
 * FarSide}), where the task's loopback cannot be reached from its network namespace.
 *
 * <p>Both halves of a task's forwarded port are one of these where it can. On the host the listener
 * is a port on loopback and the address is a socket file in an owner-only directory; in the task's
 * network namespace the listener is that socket file and the address is the task's own port on its
 * loopback. Nothing listens in the task's namespace, so nothing in the task can open a connection
 * that this carries: every connection starts at the host's loopback and ends at the task's port.
 *
 * <p><strong>Who may connect.</strong> A listener on a port is reached by every account of the
 * machine, so a relay on one carries only the connections its {@link Admission} admits, and closes
 * every other before it connects anywhere: the host's half admits only the account that opened the
 * forward ({@link SameAccount}). A socket file is reached only by whoever may enter its owner-only
 * directory, so a relay on one needs no admission.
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

    private final FarSide upstream;

    private final java.util.concurrent.Semaphore slots;

    private final Admission admission;

    private final Threads threads;

    /** Every connection open now, both ends, so that a close ends them too. */
    private final Set<Channel> open = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private volatile boolean running = true;

    /** Starts the threads that carry a connection; a test has one that cannot be started. */
    @FunctionalInterface
    interface Threads {

        /**
         * Starts a thread.
         *
         * @param name Its name.
         * @param work What it does.
         * @throws OutOfMemoryError If the system starts no further thread.
         */
        void start(String name, Runnable work);
    }

    /** Where a relay carries its connections: opens the far end of each one it admitted. */
    @FunctionalInterface
    public interface FarSide {

        /**
         * Opens the far end of one connection. Called only once the connection was admitted.
         *
         * @return The far end, which the relay closes.
         * @throws IOException If there is none; the connection is closed.
         */
        FarEnd open() throws IOException;
    }

    /** One end of a carried connection. A close from another thread ends a read or write of it. */
    public interface FarEnd extends ByteChannel {

        /**
         * Passes on that nothing more is sent to this end; what it still sends is read.
         *
         * @throws IOException If it is gone already.
         */
        void shutdownOutput() throws IOException;

        /**
         * Tells whether this end is gone once it sends no more, as a program that ended is, and so
         * takes nothing more either.
         *
         * @return {@code false} for a socket, each of whose directions ends on its own.
         */
        default boolean goneOnceSilent() {
            return false;
        }
    }

    /** An end that is a socket. */
    private record SocketEnd(SocketChannel socket) implements FarEnd {

        @Override
        public int read(final ByteBuffer into) throws IOException {
            return socket.read(into);
        }

        @Override
        public int write(final ByteBuffer from) throws IOException {
            return socket.write(from);
        }

        @Override
        public void shutdownOutput() throws IOException {
            socket.shutdownOutput();
        }

        @Override
        public boolean isOpen() {
            return socket.isOpen();
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    /** Decides, before anything is carried, whether a connection that arrived is carried at all. */
    @FunctionalInterface
    public interface Admission {

        /**
         * Returns whether a connection is carried. Called before the relay connects anywhere and
         * before it reads anything from the connection; a refused one is closed.
         *
         * @param client The accepted connection.
         * @return {@code true} to carry it.
         */
        boolean admits(SocketChannel client);
    }

    /**
     * Constructor for a listener on a socket file, which only whoever may enter its owner-only
     * directory reaches.
     *
     * @param server The bound listener on a socket file, which the relay closes.
     * @param upstream Where each connection is carried, tried in this order until one answers.
     * @throws IllegalArgumentException If the listener is on a port: every account reaches one, so
     *     a relay on it needs an {@link Admission}; or if it is not bound. The listener is closed
     *     first.
     */
    public PortRelay(ServerSocketChannel server, List<? extends SocketAddress> upstream) {
        this(onASocketFile(server), upstream, MAX_CONNECTIONS, PortRelay::onSocketFileOnly);
    }

    /**
     * Returns a listener bound to a socket file, or closes it and refuses it.
     *
     * @param server The listener.
     * @return It.
     * @throws IllegalArgumentException If it is on a port, unbound, or its address cannot be read;
     *     it is closed first, since no relay takes it.
     */
    private static ServerSocketChannel onASocketFile(ServerSocketChannel server) {
        @Nullable SocketAddress bound;
        try {
            bound = server.getLocalAddress();
        } catch (IOException ex) {
            bound = null;
        }
        if (bound instanceof UnixDomainSocketAddress) {
            return server;
        }
        try {
            server.close();
        } catch (IOException ex) {
            // Refused either way.
        }
        throw new IllegalArgumentException(
                bound == null
                        ? "A relay needs a listener bound to a socket file, and this one is not bound"
                        : "A relay on a port is reached by every account of the machine, so it"
                                + " needs a check of who connects");
    }

    /**
     * Constructor with a check of who connects.
     *
     * @param server The bound listener, which the relay closes.
     * @param upstream Where each connection is carried, tried in this order until one answers.
     * @param admission Which connections are carried; every other is closed as it arrives.
     */
    public PortRelay(
            ServerSocketChannel server,
            List<? extends SocketAddress> upstream,
            Admission admission) {
        this(server, upstream, MAX_CONNECTIONS, admission);
    }

    /**
     * Constructor with a bound on the connections carried at once.
     *
     * @param server The bound listener, which the relay closes.
     * @param upstream Where each connection is carried, tried in this order until one answers.
     * @param connections How many connections it carries at once.
     * @param admission Which connections are carried; every other is closed as it arrives.
     */
    PortRelay(
            ServerSocketChannel server,
            List<? extends SocketAddress> upstream,
            int connections,
            Admission admission) {
        this(server, upstream, connections, admission, PortRelay::ordinary);
    }

    /**
     * Constructor with what starts the threads, for a test of one that cannot be started.
     *
     * @param server The bound listener, which the relay closes.
     * @param upstream Where each connection is carried, tried in this order until one answers.
     * @param connections How many connections it carries at once.
     * @param admission Which connections are carried; every other is closed as it arrives.
     * @param threads Starts the threads that carry a connection.
     */
    PortRelay(
            ServerSocketChannel server,
            List<? extends SocketAddress> upstream,
            int connections,
            Admission admission,
            Threads threads) {
        this(server, firstOf(upstream), slots(connections), admission, threads);
    }

    private PortRelay(
            ServerSocketChannel server,
            FarSide upstream,
            java.util.concurrent.Semaphore slots,
            Admission admission,
            Threads threads) {
        this.server = server;
        this.upstream = upstream;
        this.slots = slots;
        this.admission = admission;
        this.threads = threads;
    }

    /**
     * Returns a relay for each listener of one forward, which together carry no more connections at
     * once than one relay does: each of them costs what the far side opens for it.
     *
     * @param listeners The bound listeners, each closed by its relay.
     * @param upstream Opens the far end of each admitted connection.
     * @param admission Which connections are carried; every other is closed as it arrives.
     * @return The relays, in the order of the listeners.
     */
    public static List<PortRelay> sharing(
            List<ServerSocketChannel> listeners, FarSide upstream, Admission admission) {
        return sharing(listeners, upstream, MAX_CONNECTIONS, admission);
    }

    /**
     * As {@link #sharing(List, FarSide, Admission)}, with another bound.
     *
     * @param listeners The bound listeners, each closed by its relay.
     * @param upstream Opens the far end of each admitted connection.
     * @param connections How many connections they carry at once, together.
     * @param admission Which connections are carried; every other is closed as it arrives.
     * @return The relays, in the order of the listeners.
     */
    static List<PortRelay> sharing(
            List<ServerSocketChannel> listeners,
            FarSide upstream,
            int connections,
            Admission admission) {
        final java.util.concurrent.Semaphore slots = slots(connections);
        return listeners.stream()
                .map(each -> new PortRelay(each, upstream, slots, admission, PortRelay::ordinary))
                .toList();
    }

    private static java.util.concurrent.Semaphore slots(int connections) {
        if (connections < 1) {
            throw new IllegalArgumentException("A relay carries at least one connection");
        }
        return new java.util.concurrent.Semaphore(connections);
    }

    private static FarSide firstOf(List<? extends SocketAddress> upstream) {
        if (upstream.isEmpty()) {
            throw new IllegalArgumentException("A relay needs somewhere to carry connections");
        }
        final List<SocketAddress> addresses = List.copyOf(upstream);
        return () -> new SocketEnd(connected(addresses));
    }

    /**
     * Starts an ordinary thread, never a virtual one: that waits for the runtime's poller, and in a
     * native program connections arriving as the poller starts can lose their wake-up for good.
     */
    private static void ordinary(String name, Runnable work) {
        Thread.ofPlatform().name(name).daemon(true).start(work);
    }

    /** Admits what reaches a socket file, whose directory already decides who connects. */
    private static boolean onSocketFileOnly(SocketChannel client) {
        try {
            return client.getLocalAddress() instanceof UnixDomainSocketAddress;
        } catch (IOException ex) {
            return false;
        }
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
            // A thread per connection: a page opens several, and a slow answer on one must not
            // stall the next. The slots bound how many there are.
            try {
                threads.start("porelo-port-to", () -> relay(client));
            } catch (OutOfMemoryError ex) {
                // The system starts no further thread now: this one ends as one beyond the bound
                // does, and the next is accepted.
                quietly(client);
                slots.release();
            }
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
            if (!running || !admitted(client)) {
                // Closed below, before anything is connected or read.
                return;
            }
            final FarEnd from = new SocketEnd(client);
            try (FarEnd to = upstream.open()) {
                open.add(to);
                try {
                    if (!running) {
                        return;
                    }
                    final java.util.concurrent.CountDownLatch back =
                            new java.util.concurrent.CountDownLatch(1);
                    threads.start(
                            "porelo-port-back",
                            () -> {
                                try {
                                    pump(to, from);
                                } finally {
                                    if (to.goneOnceSilent()) {
                                        // Nothing takes what the client still sends.
                                        quietly(client);
                                    }
                                    back.countDown();
                                }
                            });
                    pump(from, to);
                    back.await();
                } finally {
                    open.remove(to);
                }
            }
        } catch (IOException | OutOfMemoryError ex) {
            // Nothing answers there, or the system starts no thread for the way back: the
            // connection ends, as a refused one would.
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            open.remove(client);
            quietly(client);
            slots.release();
        }
    }

    /**
     * Copies one direction of a relayed connection until its end, then closes that direction.
     *
     * @param from Where the bytes come from.
     * @param to Where they go.
     */
    private static void pump(FarEnd from, FarEnd to) {
        final ByteBuffer buffer = ByteBuffer.allocate(16 * 1024);
        try {
            while (from.read(buffer) >= 0) {
                buffer.flip();
                while (buffer.hasRemaining()) {
                    to.write(buffer);
                }
                buffer.clear();
            }
        } catch (IOException ex) {
            // A closed connection is the normal end of a relayed request.
        }
        try {
            to.shutdownOutput();
        } catch (IOException ex) {
            // Already gone.
        }
    }

    /** Asks the admission; one that fails refuses the connection. */
    private boolean admitted(SocketChannel client) {
        try {
            return admission.admits(client);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static void quietly(Channel channel) {
        try {
            channel.close();
        } catch (IOException ex) {
            // Already gone.
        }
    }

    /**
     * Connects to the first address that answers.
     *
     * @param upstream The addresses, in the order they are tried.
     * @return The connection.
     * @throws IOException If none answers.
     */
    private static SocketChannel connected(List<SocketAddress> upstream) throws IOException {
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
