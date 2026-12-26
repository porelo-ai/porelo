package org.fuin.porelo.containers;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;
import org.fuin.porelo.supervisor.Acceptor;
import org.fuin.porelo.supervisor.Deadlines;
import org.fuin.porelo.supervisor.HttpHead;
import org.fuin.porelo.supervisor.SameAccount;
import org.jspecify.annotations.Nullable;

/**
 * Answers a build's Docker calls at a held port of this host, and carries the bytes to the ports of
 * the task's containers over the same port.
 *
 * <p>Each connection has one request. It is asked whose it is before a byte of it is read, and what
 * comes after its request is never read as another. A connection of the task comes as two sockets,
 * one for each direction, which {@link Halves} joins; the end of the client's bytes never ends an
 * answer.
 */
public final class ContainerServer implements AutoCloseable {

    /** How many calls are answered at once. */
    static final int REQUESTS = 64;

    /** How many connections to containers' ports are carried at once. */
    static final int WAYS = 256;

    /**
     * How many sockets are open at once: two for each connection, those that wait for their other
     * half, and some more for those that have not said yet what they are.
     */
    private static final int SOCKETS = 2 * (REQUESTS + WAYS) + Halves.MOST + 64;

    /** The answer to each half of a connection. */
    private static final byte[] JOINING =
            "HTTP/1.0 200 OK\r\n\r\n".getBytes(StandardCharsets.US_ASCII);

    /** How many connections are looked up together. */
    private static final int TOGETHER = 64;

    /** How long a request may take to arrive: its head, and then its body again. */
    private static final Duration ARRIVAL = Duration.ofSeconds(30);

    /** How long a client may go on sending after its answer before its connection is closed. */
    private static final Duration LINGER = Duration.ofSeconds(2);

    private static final Duration LOOK = Duration.ofMillis(200);

    private final Acceptor acceptor;

    private final Calls calls;

    private final Consumer<String> log;

    private final Duration arrival;

    private final Semaphore places = new Semaphore(SOCKETS, true);

    private final Semaphore requests = new Semaphore(REQUESTS);

    private final Semaphore ways = new Semaphore(WAYS);

    private final Set<SocketChannel> open = ConcurrentHashMap.newKeySet();

    private final Set<Engine.Way> carrying = ConcurrentHashMap.newKeySet();

    private volatile boolean closed;

    private final Deadlines deadlines = new Deadlines(LOOK);

    private final Halves halves;

    /**
     * What the server is made of.
     *
     * @param task The full id of the task's own container.
     * @param policy What the project lets a build start.
     * @param records Which containers are the task's.
     * @param engine What podman is asked through.
     * @param forwards The task's ports that stand for the containers'.
     * @param log Takes a line on what went wrong here, without anything a build sent.
     */
    public record Parts(
            String task,
            ContainerPolicy policy,
            ContainerRecords records,
            Engine engine,
            Forwards forwards,
            Consumer<String> log) {}

    /**
     * Constructor.
     *
     * @param listener The bound listener, which this closes.
     * @param account Whose connections are taken.
     * @param parts What it is made of.
     */
    public ContainerServer(
            final ServerSocketChannel listener, final SameAccount account, final Parts parts) {
        this(listener, account::admitted, parts, ARRIVAL);
    }

    /** Constructor for a test that does not wait as long for a request. */
    ContainerServer(
            final ServerSocketChannel listener,
            final Acceptor.Accounts accounts,
            final Parts parts,
            final Duration arrival) {
        this.acceptor = new Acceptor(listener, accounts, TOGETHER, places, LOOK);
        this.calls = new Calls(parts);
        this.log = parts.log();
        this.arrival = arrival;
        this.halves = new Halves(deadlines, arrival, this::ended);
    }

    /** Serves until it is closed, or until accepting keeps failing. */
    public void serve() {
        try {
            acceptor.accept(this::begin);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            acceptor.close();
        }
    }

    /** On an ordinary thread: a virtual one can lose its wake-up in a native program. */
    private void begin(final SocketChannel client) {
        open.add(client);
        try {
            Thread.ofPlatform().name("porelo-containers").daemon(true).start(() -> served(client));
        } catch (OutOfMemoryError ex) {
            // The system starts no further thread now: this one ends, and the next is accepted.
            ended(client);
        }
    }

    private void ended(final SocketChannel client) {
        open.remove(client);
        Acceptor.quietly(client);
        places.release();
    }

    private void served(final SocketChannel client) {
        boolean handed = false;
        try (Deadlines.Deadline deadline =
                deadlines.watch(arrival, () -> Acceptor.quietly(client))) {
            final InputStream in = new BufferedInputStream(Channels.newInputStream(client));
            final Connection connection = Connection.single(client, in);
            final HttpHead head = head(connection, deadline);
            if (head == null) {
                return;
            }
            if (!"CONNECT".equals(head.method())) {
                asked(connection, head, deadline);
                return;
            }
            final Half half;
            try {
                half = Half.read(head.target(), client, in);
            } catch (Refused ex) {
                new Reply(connection.out(), false)
                        .refused(ex.status(), String.valueOf(ex.getMessage()));
                linger(connection, deadline);
                return;
            }
            deadline.close();
            // At once: the other half is only opened after it.
            connection.out().write(JOINING);
            connection.out().flush();
            handed = true;
            half(half);
        } catch (IOException ex) {
            // A client that goes away while it is answered is not this server's to solve.
            return;
        } finally {
            if (!handed) {
                ended(client);
            }
        }
    }

    /** Serves the connection a half completes; one that has to wait is served by its other half. */
    private void half(final Half half) throws IOException {
        final Connection connection = halves.arrived(half);
        if (connection == null) {
            return;
        }
        try {
            if (!half.target().equals(Half.API)) {
                carried(connection, half.target());
                return;
            }
            try (Deadlines.Deadline deadline = deadlines.watch(arrival, connection::close)) {
                final HttpHead head = head(connection, deadline);
                if (head != null) {
                    asked(connection, head, deadline);
                }
            }
        } finally {
            halves.ended(half.key());
            connection.sockets().forEach(this::ended);
        }
    }

    /** Reads a request's head, or answers one that cannot be read and gives {@code null}. */
    private @Nullable HttpHead head(final Connection connection, final Deadlines.Deadline deadline)
            throws IOException {
        try {
            final HttpHead head = HttpHead.readStrict(connection.in());
            if (head != null) {
                head.requireOneFraming();
            }
            return head;
        } catch (IOException ex) {
            new Reply(connection.out(), false)
                    .refused(400, "the request cannot be read in one way");
            linger(connection, deadline);
            return null;
        }
    }

    private void asked(
            final Connection connection, final HttpHead head, final Deadlines.Deadline deadline)
            throws IOException {
        deadline.in(arrival);
        if (!answered(connection, head, deadline)) {
            linger(connection, deadline);
        }
    }

    /** Answers a call, and tells whether what the client still sends is read elsewhere. */
    private boolean answered(
            final Connection connection, final HttpHead head, final Deadlines.Deadline deadline)
            throws IOException {
        final Reply reply = new Reply(connection.out(), "HEAD".equals(head.method()));
        if (!requests.tryAcquire()) {
            reply.refused(
                    503, REQUESTS + " calls are at work already, the most a task has at once");
            return false;
        }
        String named = "a call";
        try {
            final Call call = new Call(head, connection, deadline::close);
            named = call.named();
            calls.answer(call, reply);
            return call.dropping();
        } catch (Refused ex) {
            refused(reply, ex.status(), String.valueOf(ex.getMessage()));
        } catch (HttpHead.TooLarge ex) {
            refused(reply, 413, "the request is larger than 1 MiB");
        } catch (EngineException ex) {
            refused(reply, 500, String.valueOf(ex.getMessage()));
        } catch (RuntimeException ex) {
            // Its message may hold what the build sent, so only its kind is told.
            log.accept("porelo: containers: " + ex.getClass().getName() + " at a call");
            refused(reply, 500, "the server failed at " + named);
        } catch (IOException ex) {
            refused(reply, 400, "the request ended early or cannot be read");
        } finally {
            requests.release();
        }
        return false;
    }

    private static void refused(final Reply reply, final int status, final String message)
            throws IOException {
        if (!reply.begun()) {
            reply.refused(status, message);
        }
    }

    /**
     * Ends an answered connection from this side first and reads what is still sent, unseen: closed
     * with bytes unread, the system would take the answer back before the client has it.
     */
    private void linger(final Connection connection, final Deadlines.Deadline before)
            throws IOException {
        before.close();
        try (Deadlines.Deadline deadline = deadlines.watch(LINGER, connection::close)) {
            connection.endOutput();
            final byte[] dropped = new byte[4096];
            while (connection.in().read(dropped) >= 0) {
                // Dropped.
            }
        }
    }

    /**
     * Carries a connection into a container. One that is refused is only closed: its two heads are
     * answered already, and what follows them is the container's.
     */
    private void carried(final Connection connection, final String target) {
        if (!ways.tryAcquire()) {
            return;
        }
        try {
            final Engine.Way way;
            try {
                way = calls.connect(target);
            } catch (Refused | EngineException ex) {
                return;
            }
            carrying.add(way);
            try (way) {
                if (!closed) {
                    bothWays(connection, way);
                }
            } finally {
                carrying.remove(way);
            }
        } finally {
            ways.release();
        }
    }

    /**
     * Carries until the program in the container has ended. The client's end of its side is handed
     * on and ends nothing else; the program's end leaves the client {@link #LINGER} to end its own.
     */
    private void bothWays(final Connection connection, final Engine.Way way) {
        connection.watch(way::close);
        final CountDownLatch back = new CountDownLatch(1);
        Thread.ofPlatform()
                .name("porelo-containers-back")
                .daemon(true)
                .start(
                        () -> {
                            try {
                                way.output().transferTo(connection.out());
                                connection.endOutput();
                            } catch (IOException ex) {
                                // The client is gone, and with it what the program still sends.
                                way.close();
                            } finally {
                                back.countDown();
                                deadlines.watch(LINGER, connection::close);
                            }
                        });
        final OutputStream to = way.input();
        final byte[] buffer = new byte[16 * 1024];
        boolean taken = true;
        try {
            int read;
            while ((read = connection.in().read(buffer)) >= 0) {
                // Read on after the program's end too, or its last bytes would be taken back.
                taken = taken && given(to, buffer, read);
            }
        } catch (IOException ex) {
            // A closed connection is the normal end of a carried one.
        }
        way.endInput();
        try {
            back.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean given(final OutputStream to, final byte[] bytes, final int length) {
        try {
            to.write(bytes, 0, length);
            to.flush();
            return true;
        } catch (IOException ex) {
            return false;
        }
    }

    /**
     * Takes no further connection, waits for the containers that are being made, and ends every
     * stream and forward. The containers themselves are {@link ContainerCleanup}'s to remove.
     */
    @Override
    public void close() {
        acceptor.close();
        closed = true;
        calls.close();
        carrying.forEach(Engine.Way::close);
        open.forEach(Acceptor::quietly);
        deadlines.close();
    }
}
