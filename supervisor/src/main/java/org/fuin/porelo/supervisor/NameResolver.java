package org.fuin.porelo.supervisor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * Answers a task's name lookups itself and asks no other resolver.
 *
 * <p>A lookup the task sent as a datagram arrives over a connection of its own, which the task's
 * forwarder opens ({@link LookupListener}): carried on as a datagram, it is lost where another
 * program of this host has the port it leaves from. What the task asks over TCP arrives at a second
 * listener as standard DNS, each question behind its length.
 *
 * <p>A name the task may reach has one address, at which its connections come to the proxy; a
 * declared service of this host has this host's; every other name does not exist. Any other type of
 * a name that exists is answered empty, so no client is given an IPv6 address, or the keys that
 * would hide the server name from the proxy.
 *
 * <p>Each question is one line of the log, {@code <UTC time> <type> <name> allowed|refused}. An
 * answer may not be kept, so a name taken back is gone at the next question.
 */
public final class NameResolver implements Runnable, AutoCloseable {

    /** Decides whose lookups are answered. */
    @FunctionalInterface
    public interface Askers {

        /**
         * Tells which connections are answered, by what is so once all of them have arrived.
         *
         * @param peers Their far addresses.
         * @param here The address they arrived at.
         * @return Those that are.
         */
        Set<InetSocketAddress> admitted(Set<InetSocketAddress> peers, InetSocketAddress here);
    }

    /** How many connections of standard DNS it answers at once; one more is closed. */
    static final int MAX_CONNECTIONS = 64;

    /** The limit of one question, before the limit factor. */
    private static final Duration QUESTION = Duration.ofSeconds(10);

    private static final int MAX_FAILURES = 10;

    private static final Duration BACK_OFF = Duration.ofMillis(100);

    private static final int HEADER = 12;

    private static final int LONGEST_NAME = 255;

    private static final int ADDRESS = 1;

    private static final int INTERNET = 1;

    private static final int FORMAT_ERROR = 1;

    private static final int NO_SUCH_NAME = 3;

    private static final int NOT_IMPLEMENTED = 4;

    private static final Map<Integer, String> TYPES =
            Map.ofEntries(
                    Map.entry(ADDRESS, "A"),
                    Map.entry(2, "NS"),
                    Map.entry(5, "CNAME"),
                    Map.entry(6, "SOA"),
                    Map.entry(12, "PTR"),
                    Map.entry(15, "MX"),
                    Map.entry(16, "TXT"),
                    Map.entry(28, "AAAA"),
                    Map.entry(33, "SRV"),
                    Map.entry(64, "SVCB"),
                    Map.entry(65, "HTTPS"),
                    Map.entry(255, "ANY"));

    private final LookupListener lookups;

    private final ServerSocketChannel tcp;

    private final TaskNames names;

    private final byte[] proxy;

    private final byte @Nullable [] host;

    private final PortRelay.Admission admission;

    private final TaskLog log;

    private final Duration question;

    private final Semaphore slots = new Semaphore(MAX_CONNECTIONS);

    private final Set<SocketChannel> open = ConcurrentHashMap.newKeySet();

    private volatile boolean running = true;

    /**
     * Constructor.
     *
     * @param lookups The bound listener for single lookups, which the resolver closes.
     * @param tcp The bound listener for standard DNS, which the resolver closes.
     * @param names What the task may reach.
     * @param proxy The address of every name it may reach.
     * @param host The address of this host's declared services, or {@code null} where there are
     *     none.
     * @param admission Which connections of standard DNS are answered.
     * @param askers Whose lookups are answered; any other is closed without a line, since each
     *     could be one of very many.
     * @param log Takes each question's line.
     * @param limits The factors its time limits follow.
     */
    public NameResolver(
            ServerSocketChannel lookups,
            ServerSocketChannel tcp,
            TaskNames names,
            Inet4Address proxy,
            @Nullable Inet4Address host,
            PortRelay.Admission admission,
            Askers askers,
            Consumer<String> log,
            LimitFactors limits) {
        this(
                lookups,
                tcp,
                names,
                proxy,
                host,
                admission,
                askers,
                new TaskLog(log, Clock.systemUTC()),
                limit(limits));
    }

    /** Constructor with the clock and the time limit, for a test. */
    NameResolver(
            ServerSocketChannel lookups,
            ServerSocketChannel tcp,
            TaskNames names,
            Inet4Address proxy,
            @Nullable Inet4Address host,
            PortRelay.Admission admission,
            Askers askers,
            TaskLog log,
            Duration question) {
        this.tcp = tcp;
        this.names = names;
        this.proxy = proxy.getAddress();
        this.host = host == null ? null : host.getAddress();
        this.admission = admission;
        this.log = log;
        this.question = question;
        this.lookups = new LookupListener(lookups, askers, this::answer, question);
    }

    /**
     * Returns how long a lookup may take from its admission to its answer written, and a connection
     * of standard DNS for each question.
     *
     * @param limits The account's factors.
     * @return It.
     */
    public static Duration limit(LimitFactors limits) {
        return limits.machines(QUESTION);
    }

    /** Answers until it is closed, or until one of its two listeners keeps failing. */
    @Override
    public void run() {
        final Thread connections =
                Thread.ofPlatform().name("porelo-names-tcp").daemon(true).start(this::accept);
        try {
            lookups.run();
        } finally {
            close();
            connections.interrupt();
        }
    }

    private void accept() {
        try (Deadlines deadlines = new Deadlines(look())) {
            int failed = 0;
            while (running) {
                final SocketChannel client;
                try {
                    client = tcp.accept();
                    failed = 0;
                } catch (IOException ex) {
                    failed++;
                    if (!running || failed >= MAX_FAILURES) {
                        return;
                    }
                    Thread.sleep(BACK_OFF.multipliedBy(failed));
                    continue;
                }
                if (!slots.tryAcquire()) {
                    quietly(client);
                    continue;
                }
                Thread.ofVirtual().name("porelo-names").start(() -> serve(client, deadlines));
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            close();
        }
    }

    private Duration look() {
        final Duration part = question.dividedBy(5);
        return part.compareTo(Duration.ofSeconds(1)) > 0 ? Duration.ofSeconds(1) : part;
    }

    /** Answers the questions of one connection, each behind its length in two bytes. */
    private void serve(SocketChannel client, Deadlines deadlines) {
        open.add(client);
        try (client;
                Deadlines.Deadline deadline = deadlines.watch(question, () -> quietly(client))) {
            if (!running || !admission.admits(client)) {
                return;
            }
            final InputStream in = Channels.newInputStream(client);
            while (true) {
                deadline.in(question);
                final byte[] length = in.readNBytes(2);
                if (length.length < 2) {
                    return;
                }
                final int size = (length[0] & 0xff) << 8 | length[1] & 0xff;
                final byte[] asked = in.readNBytes(size);
                final byte[] answer = asked.length < size ? null : answer(ByteBuffer.wrap(asked));
                if (answer == null) {
                    return;
                }
                final ByteBuffer out = ByteBuffer.allocate(2 + answer.length);
                out.putShort((short) answer.length).put(answer).flip();
                while (out.hasRemaining()) {
                    client.write(out);
                }
            }
        } catch (IOException | RuntimeException ex) {
            // The client went, or its time was over: it asks again.
        } finally {
            open.remove(client);
            slots.release();
        }
    }

    /**
     * Answers one message.
     *
     * @param message What was sent.
     * @return The answer, or {@code null} for what is no question and gets none.
     */
    byte @Nullable [] answer(ByteBuffer message) {
        if (message.remaining() < HEADER) {
            return null;
        }
        final short id = message.getShort();
        final int flags = message.getShort() & 0xffff;
        final int questions = message.getShort() & 0xffff;
        message.position(message.position() + 6);
        if ((flags & 0x8000) != 0) {
            // An answer: answering one could go on without end.
            return null;
        }
        if ((flags & 0x7800) != 0) {
            return answered(id, flags, NOT_IMPLEMENTED, new byte[0], null);
        }
        final ByteArrayOutputStream asked = new ByteArrayOutputStream();
        final StringBuilder name = new StringBuilder();
        final int type;
        final int kind;
        try {
            if (questions != 1 || !name(message, asked, name)) {
                return answered(id, flags, FORMAT_ERROR, new byte[0], null);
            }
            type = message.getShort() & 0xffff;
            kind = message.getShort() & 0xffff;
        } catch (BufferUnderflowException ex) {
            return answered(id, flags, FORMAT_ERROR, new byte[0], null);
        }
        asked.write(type >> 8);
        asked.write(type);
        asked.write(kind >> 8);
        asked.write(kind);
        final String plain = HostName.plain(name.toString());
        final boolean here = plain != null && host != null && names.hostService(plain);
        final boolean allowed = here || plain != null && names.reaches(plain);
        log.line(
                TYPES.getOrDefault(type, "TYPE" + type),
                name.isEmpty() ? "." : name.toString(),
                allowed ? "allowed" : "refused");
        final boolean address = allowed && type == ADDRESS && kind == INTERNET;
        return answered(
                id,
                flags,
                allowed ? 0 : NO_SUCH_NAME,
                asked.toByteArray(),
                !address ? null : here ? host : proxy);
    }

    /** Reads the name asked for, as it was sent and as text; a pointer is none in a question. */
    private static boolean name(ByteBuffer from, ByteArrayOutputStream sent, StringBuilder text) {
        while (true) {
            final int length = from.get() & 0xff;
            sent.write(length);
            if (length == 0) {
                return sent.size() <= LONGEST_NAME;
            }
            if (length > 63 || sent.size() + length > LONGEST_NAME) {
                return false;
            }
            final byte[] label = new byte[length];
            from.get(label);
            sent.writeBytes(label);
            if (!text.isEmpty()) {
                text.append('.');
            }
            // A dot within a label is no separator, so it must not read as one.
            text.append(new String(label, StandardCharsets.ISO_8859_1).replace('.', '?'));
        }
    }

    private static byte[] answered(
            short id, int flags, int code, byte[] question, byte @Nullable [] address) {
        final ByteBuffer answer = ByteBuffer.allocate(HEADER + question.length + 16);
        answer.putShort(id);
        // An answer, to the same kind of question, recursion wanted as asked and available.
        answer.putShort((short) (0x8000 | flags & 0x7900 | 0x0080 | code));
        answer.putShort((short) (question.length == 0 ? 0 : 1));
        answer.putShort((short) (address == null ? 0 : 1));
        answer.putInt(0);
        answer.put(question);
        if (address != null) {
            // The name asked for, by a pointer to it; not to be kept.
            answer.putShort((short) (0xc000 | HEADER));
            answer.putShort((short) ADDRESS);
            answer.putShort((short) INTERNET);
            answer.putInt(0);
            answer.putShort((short) address.length);
            answer.put(address);
        }
        final byte[] sent = new byte[answer.position()];
        answer.flip().get(sent);
        return sent;
    }

    private static void quietly(SocketChannel channel) {
        try {
            channel.close();
        } catch (IOException ex) {
            // Already gone.
        }
    }

    /** Stops answering and ends every connection. */
    @Override
    public void close() {
        running = false;
        lookups.close();
        try {
            tcp.close();
        } catch (IOException ex) {
            // Nothing useful to do while shutting down.
        }
        open.forEach(NameResolver::quietly);
    }
}
