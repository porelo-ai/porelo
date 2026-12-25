package org.fuin.porelo.supervisor;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.StandardProtocolFamily;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.time.Clock;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * Carries a task's web connections to the servers it may reach by name, and closes every other.
 *
 * <p>The name is the server name of a TLS connection's first message, which is passed on as it came
 * and never opened, or the Host header of a plain request, of which each connection carries one.
 *
 * <p><strong>Where it connects.</strong> It runs in this host's network, so a name whose address
 * leads back to this host is refused ({@link HostAddresses}), and it connects to the very address
 * it checked: the name is looked up once. This host's own resolver answers, so a name only a VPN
 * knows works as it does for the person; the runtime keeps an answer for 30 seconds.
 *
 * <p>Each connection is told in one line when it is let through or refused, and in another when a
 * time limit ended it.
 */
public final class EgressProxy implements Runnable, AutoCloseable {

    /**
     * How many connections it carries at once; one more is closed as it arrives. Two descriptors
     * each, on two proxies, stay with at most 2,048 connections of the resolver's below 4,096, the
     * usual hard limit, to which the program raises its own.
     */
    static final int MAX_CONNECTIONS = 192;

    /** How many names are looked up at once, each on a thread of its own. */
    private static final int LOOKUPS = 16;

    private static final int MAX_FAILED_ACCEPTS = 10;

    private static final Duration BACK_OFF = Duration.ofMillis(100);

    /** What a connection speaks. */
    public enum Speaks {
        /** TLS, carried to port 443. */
        TLS("tls", 443),
        /** Plain HTTP, carried to port 80. */
        HTTP("http", 80);

        private final String word;

        private final int port;

        Speaks(String word, int port) {
            this.word = word;
            this.port = port;
        }
    }

    /**
     * How long each wait may take.
     *
     * @param first Until the first message is whole.
     * @param connect Until the server is looked up and connected.
     * @param idle Between two bytes, in either direction.
     * @param half The same, once one side sent its last.
     * @param linger For the client to end, once a plain answer is carried.
     */
    record Waits(Duration first, Duration connect, Duration idle, Duration half, Duration linger) {

        static Waits of(LimitFactors limits) {
            return new Waits(
                    limits.machines(Duration.ofSeconds(10)),
                    limits.services(Duration.ofSeconds(30)),
                    limits.services(Duration.ofHours(1)),
                    limits.services(Duration.ofMinutes(10)),
                    limits.machines(Duration.ofSeconds(5)));
        }

        /** How often the deadlines are looked at: often enough for the shortest. */
        Duration look() {
            final Duration part = (first.compareTo(linger) < 0 ? first : linger).dividedBy(5);
            return part.compareTo(Duration.ofSeconds(1)) > 0 ? Duration.ofSeconds(1) : part;
        }
    }

    /** The machine's network, which a test stands in for. */
    interface Network {

        /** Returns every address of a name. */
        List<InetAddress> addresses(String name) throws IOException;

        /** Returns this host's own addresses, as they are now. */
        Collection<HostAddresses.Own> own() throws IOException;

        /** Connects to an address, within a time. */
        void connect(SocketChannel server, InetSocketAddress to, Duration within)
                throws IOException;
    }

    private static final Network MACHINE =
            new Network() {
                @Override
                public List<InetAddress> addresses(String name) throws IOException {
                    return List.of(InetAddress.getAllByName(name));
                }

                @Override
                public Collection<HostAddresses.Own> own() throws IOException {
                    return HostAddresses.own();
                }

                @Override
                public void connect(SocketChannel server, InetSocketAddress to, Duration within)
                        throws IOException {
                    server.socket().connect(to, (int) Math.max(1, within.toMillis()));
                }
            };

    private final ServerSocketChannel listener;

    private final Speaks speaks;

    private final TaskNames names;

    private final PortRelay.Admission admission;

    private final TaskLog log;

    private final Waits waits;

    private final Network network;

    private final Semaphore slots;

    private final Semaphore lookups = new Semaphore(LOOKUPS, true);

    private final Set<Connection> open = ConcurrentHashMap.newKeySet();

    private volatile boolean running = true;

    /**
     * Constructor.
     *
     * @param listener The bound listener, which the proxy closes.
     * @param speaks What the connections to it speak.
     * @param names What the task may reach.
     * @param admission Which connections are carried at all.
     * @param log Takes each line of the proxy's log.
     * @param limits The factors its time limits follow.
     */
    public EgressProxy(
            ServerSocketChannel listener,
            Speaks speaks,
            TaskNames names,
            PortRelay.Admission admission,
            Consumer<String> log,
            LimitFactors limits) {
        this(
                listener,
                speaks,
                names,
                admission,
                new TaskLog(log, Clock.systemUTC()),
                Waits.of(limits),
                MACHINE,
                MAX_CONNECTIONS);
    }

    /** Constructor with the machine's network and every bound, for a test. */
    EgressProxy(
            ServerSocketChannel listener,
            Speaks speaks,
            TaskNames names,
            PortRelay.Admission admission,
            TaskLog log,
            Waits waits,
            Network network,
            int connections) {
        this.listener = listener;
        this.speaks = speaks;
        this.names = names;
        this.admission = admission;
        this.log = log;
        this.waits = waits;
        this.network = network;
        this.slots = new Semaphore(connections);
    }

    /** Carries connections until it is closed, or until accepting them keeps failing. */
    @Override
    public void run() {
        try (Deadlines deadlines = new Deadlines(waits.look())) {
            int failed = 0;
            while (running) {
                final SocketChannel client;
                try {
                    client = listener.accept();
                    failed = 0;
                } catch (IOException ex) {
                    failed++;
                    if (!running || failed >= MAX_FAILED_ACCEPTS) {
                        return;
                    }
                    Thread.sleep(BACK_OFF.multipliedBy(failed));
                    continue;
                }
                if (!slots.tryAcquire()) {
                    log.line(speaks.word, "-", "refused: too many connections at once");
                    quietly(client);
                    continue;
                }
                Thread.ofVirtual().name("porelo-egress").start(() -> serve(client, deadlines));
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            close();
        }
    }

    private void serve(SocketChannel client, Deadlines deadlines) {
        try (Connection connection = new Connection(client, deadlines)) {
            if (!running) {
                return;
            }
            try {
                if (admission.admits(client)) {
                    connection.serve();
                }
            } catch (Refusal ex) {
                connection.told("refused: " + ex.getMessage());
            } catch (IOException | RuntimeException ex) {
                // What the system or this host's resolver said of it.
                connection.told("failed: " + ex);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        } finally {
            slots.release();
        }
    }

    /** One connection of the task, with the server's once there is one. */
    private final class Connection implements AutoCloseable {

        private final SocketChannel client;

        private final Deadlines.Deadline deadline;

        private final AtomicBoolean ended = new AtomicBoolean();

        private volatile @Nullable SocketChannel server;

        private volatile String name = "-";

        /** What is said when the deadline passes, or {@code null} for nothing. */
        private volatile @Nullable String late;

        private volatile boolean half;

        private boolean answered;

        Connection(SocketChannel client, Deadlines deadlines) {
            this.client = client;
            this.late = "refused: no whole first message within " + seconds(waits.first());
            this.deadline = deadlines.watch(waits.first(), this::late);
            open.add(this);
        }

        void serve() throws IOException, InterruptedException {
            final InputStream in = Channels.newInputStream(client);
            if (speaks == Speaks.TLS) {
                final FirstBytes first = new FirstBytes(in);
                final SocketChannel to = connected(ClientHello.read(first).name());
                final Thread back = carrying(to);
                try {
                    write(ByteBuffer.wrap(first.taken()), to);
                    pump(in, to);
                } catch (IOException ex) {
                    abort();
                }
                back.join();
                return;
            }
            final InputStream buffered = new BufferedInputStream(in);
            final PlainRequest request = PlainRequest.read(buffered);
            final SocketChannel to = connected(request.host());
            final Thread back = carrying(to);
            pass(request, buffered, Channels.newOutputStream(to));
            back.join();
        }

        /** Starts the way back, on which a plain answer may come before the request is whole. */
        private Thread carrying(SocketChannel to) {
            late = "ended: nothing was carried within " + seconds(waits.idle());
            progress();
            return Thread.ofVirtual()
                    .name("porelo-egress-back")
                    .start(
                            () -> {
                                back(to);
                                if (speaks == Speaks.HTTP) {
                                    // Whatever else the client sends is no part of this request.
                                    answered();
                                }
                            });
        }

        private void back(SocketChannel from) {
            final InputStream in = Channels.newInputStream(from);
            if (speaks == Speaks.TLS) {
                pump(in, client);
                return;
            }
            final InputStream answer = new BufferedInputStream(progressing(in));
            try {
                PlainAnswer.heads(answer, Channels.newOutputStream(client));
            } catch (Refusal ex) {
                told("ended: " + ex.getMessage());
                abort();
                return;
            } catch (IOException ex) {
                abort();
                return;
            }
            pump(answer, client);
        }

        private void pass(PlainRequest request, InputStream in, OutputStream to) {
            try {
                request.pass(progressing(in), to);
            } catch (Refusal ex) {
                told("ended: " + ex.getMessage());
                abort();
                return;
            } catch (IOException ex) {
                // The server takes no more of it; its answer may still come.
            }
            try {
                // Read and left out: closed with bytes unread, the client could lose the answer.
                final byte[] past = new byte[8 * 1024];
                while (in.read(past) >= 0) {
                    continue;
                }
                half = true;
                progress();
            } catch (IOException ex) {
                abort();
            }
        }

        private InputStream progressing(InputStream in) {
            return new java.io.FilterInputStream(in) {
                @Override
                public int read() throws IOException {
                    progress();
                    return super.read();
                }

                @Override
                public int read(byte[] into, int offset, int length) throws IOException {
                    progress();
                    return super.read(into, offset, length);
                }
            };
        }

        /** Looks the name up once, and connects to the first of its addresses that may be. */
        private SocketChannel connected(String asked) throws IOException, InterruptedException {
            name = asked;
            if (!names.reaches(asked)) {
                throw new Refusal("the task may not reach this name");
            }
            late = "failed: not connected within " + seconds(waits.connect());
            deadline.in(waits.connect());
            final List<InetAddress> found = addresses(asked);
            final Collection<HostAddresses.Own> own = network.own();
            String refused = "it has no address";
            @Nullable IOException failed = null;
            for (final InetAddress address : found) {
                final String why = HostAddresses.refusal(address, own);
                if (why != null) {
                    refused = "its address " + address.getHostAddress() + " is " + why;
                    continue;
                }
                final SocketChannel to =
                        SocketChannel.open(
                                address instanceof Inet6Address
                                        ? StandardProtocolFamily.INET6
                                        : StandardProtocolFamily.INET);
                server = to;
                if (ended.get()) {
                    // Closed meanwhile, without this one.
                    quietly(to);
                    throw new IOException("closed while connecting");
                }
                try {
                    network.connect(
                            to,
                            new InetSocketAddress(address, speaks.port),
                            waits.connect().dividedBy(found.size()));
                    log.line(speaks.word, asked, "allowed: " + address.getHostAddress());
                    return to;
                } catch (IOException ex) {
                    quietly(to);
                    if (failed != null) {
                        ex.addSuppressed(failed);
                    }
                    failed = ex;
                }
            }
            throw failed == null ? new Refusal(refused) : failed;
        }

        /**
         * On an ordinary thread: a lookup is a native call, which holds a virtual one's carrier.
         */
        private List<InetAddress> addresses(String asked) throws IOException, InterruptedException {
            final long until = System.nanoTime() + waits.connect().toNanos();
            if (!lookups.tryAcquire(waits.connect().toNanos(), TimeUnit.NANOSECONDS)) {
                throw new IOException("too many names are looked up at once");
            }
            final CompletableFuture<List<InetAddress>> found = new CompletableFuture<>();
            try {
                Thread.ofPlatform()
                        .name("porelo-egress-lookup")
                        .daemon(true)
                        .start(
                                () -> {
                                    try {
                                        found.complete(network.addresses(asked));
                                    } catch (IOException | RuntimeException ex) {
                                        found.completeExceptionally(ex);
                                    } finally {
                                        lookups.release();
                                    }
                                });
            } catch (OutOfMemoryError ex) {
                lookups.release();
                throw new IOException("the system starts no further thread", ex);
            }
            try {
                return found.get(until - System.nanoTime(), TimeUnit.NANOSECONDS);
            } catch (ExecutionException ex) {
                throw ex.getCause() instanceof IOException io ? io : new IOException(ex.getCause());
            } catch (TimeoutException ex) {
                throw new IOException("this host's resolver did not answer in time", ex);
            }
        }

        /** Carries one direction to its end, and then ends that direction alone. */
        private void pump(InputStream from, SocketChannel to) {
            final byte[] buffer = new byte[16 * 1024];
            try {
                for (int read = from.read(buffer); read >= 0; read = from.read(buffer)) {
                    write(ByteBuffer.wrap(buffer, 0, read), to);
                }
                half = true;
                progress();
                to.shutdownOutput();
            } catch (IOException ex) {
                // One side is gone, so nothing carried for the other means anything any more.
                abort();
            }
        }

        private void write(ByteBuffer bytes, SocketChannel to) throws IOException {
            progress();
            while (bytes.hasRemaining()) {
                to.write(bytes);
                progress();
            }
        }

        private synchronized void progress() {
            if (!answered) {
                deadline.in(half ? waits.half() : waits.idle());
            }
        }

        /** Leaves the client a moment to end; nothing it still sends makes that longer. */
        private synchronized void answered() {
            answered = true;
            late = null;
            deadline.in(waits.linger());
        }

        private void late() {
            final String said = late;
            if (said != null) {
                told(said);
                abort();
            } else {
                close();
            }
        }

        /** Tells how it ended, once: what follows from an end is no second one. */
        void told(String how) {
            if (!ended.getAndSet(true) && running) {
                log.line(speaks.word, name, how);
            }
        }

        /** Ends it as broken off, so what the client has of an answer does not read as whole. */
        void abort() {
            try {
                client.setOption(StandardSocketOptions.SO_LINGER, 0);
            } catch (IOException | RuntimeException ex) {
                // Already gone.
            }
            close();
        }

        @Override
        public void close() {
            ended.set(true);
            open.remove(this);
            deadline.close();
            quietly(client);
            final SocketChannel to = server;
            if (to != null) {
                quietly(to);
            }
        }
    }

    private static String seconds(Duration limit) {
        return limit.toSeconds() + " s";
    }

    private static void quietly(SocketChannel channel) {
        try {
            channel.close();
        } catch (IOException ex) {
            // Already gone.
        }
    }

    /** Stops listening and ends every connection it carries. */
    @Override
    public void close() {
        running = false;
        try {
            listener.close();
        } catch (IOException ex) {
            // Nothing useful to do while shutting down.
        }
        open.forEach(Connection::abort);
    }
}
