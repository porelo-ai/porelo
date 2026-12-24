package org.fuin.porelo.supervisor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardSocketOptions;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.DatagramChannel;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * Answers a task's name lookups itself, over UDP and TCP, and asks no other resolver.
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

    /** Decides whose datagrams are answered. */
    @FunctionalInterface
    public interface Senders {

        /**
         * Tells which datagrams are answered, by what is so once all of them have arrived.
         *
         * @param senders Where they came from.
         * @param receiver The address they were received at.
         * @return Those that are.
         */
        Set<InetSocketAddress> admitted(Set<InetSocketAddress> senders, InetSocketAddress receiver);
    }

    /** How many TCP connections it answers at once; one more is closed as it arrives. */
    static final int MAX_CONNECTIONS = 64;

    /** How long a TCP connection has for each whole question, before the limit factor. */
    private static final Duration QUESTION = Duration.ofSeconds(10);

    /** What is asked for the socket's own buffer; the system gives as much as it allows. */
    private static final int BUFFER = 4 * 1024 * 1024;

    /** How many datagrams wait at most to be answered. */
    private static final int MAX_WAITING = 1024;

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

    private final DatagramChannel udp;

    private final ServerSocketChannel tcp;

    private final TaskNames names;

    private final byte[] proxy;

    private final byte @Nullable [] host;

    private final PortRelay.Admission admission;

    private final Senders senders;

    private final TaskLog log;

    private final Duration question;

    private final BlockingQueue<Question> waiting = new LinkedBlockingQueue<>(MAX_WAITING);

    private final Semaphore slots = new Semaphore(MAX_CONNECTIONS);

    private final Set<SocketChannel> open = ConcurrentHashMap.newKeySet();

    private volatile boolean running = true;

    /**
     * Constructor.
     *
     * @param udp The bound datagram socket, which the resolver closes.
     * @param tcp The bound listener, which the resolver closes.
     * @param names What the task may reach.
     * @param proxy The address of every name it may reach.
     * @param host The address of this host's declared services, or {@code null} where there are
     *     none.
     * @param admission Which TCP connections are answered.
     * @param senders Whose datagrams are answered; any other is dropped without a line, since each
     *     could be one of very many.
     * @param log Takes each question's line.
     * @param limits The factors its time limit follows.
     */
    public NameResolver(
            DatagramChannel udp,
            ServerSocketChannel tcp,
            TaskNames names,
            Inet4Address proxy,
            @Nullable Inet4Address host,
            PortRelay.Admission admission,
            Senders senders,
            Consumer<String> log,
            LimitFactors limits) {
        this(
                udp,
                tcp,
                names,
                proxy,
                host,
                admission,
                senders,
                new TaskLog(log, Clock.systemUTC()),
                limits.machines(QUESTION));
    }

    /** Constructor with the clock and the time limit, for a test. */
    NameResolver(
            DatagramChannel udp,
            ServerSocketChannel tcp,
            TaskNames names,
            Inet4Address proxy,
            @Nullable Inet4Address host,
            PortRelay.Admission admission,
            Senders senders,
            TaskLog log,
            Duration question) {
        this.udp = udp;
        this.tcp = tcp;
        this.names = names;
        this.proxy = proxy.getAddress();
        this.host = host == null ? null : host.getAddress();
        this.admission = admission;
        this.senders = senders;
        this.log = log;
        this.question = question;
    }

    private record Question(InetSocketAddress from, byte[] message) {}

    /** Answers until it is closed, or until one of its two sockets keeps failing. */
    @Override
    public void run() {
        try {
            udp.setOption(StandardSocketOptions.SO_RCVBUF, BUFFER);
        } catch (IOException ex) {
            // It has less room for a burst then.
        }
        final Thread connections =
                Thread.ofPlatform().name("porelo-names-tcp").daemon(true).start(this::accept);
        final Thread answers =
                Thread.ofPlatform().name("porelo-names-udp").daemon(true).start(this::answer);
        try {
            // It only receives: a build asks many names at once, and what waits in the socket while
            // their senders are looked up would soon be more than the system keeps.
            final ByteBuffer buffer = ByteBuffer.allocate(4096);
            int failed = 0;
            while (running) {
                try {
                    final SocketAddress from = udp.receive(buffer.clear());
                    final byte[] message = new byte[buffer.flip().remaining()];
                    buffer.get(message);
                    if (from instanceof InetSocketAddress sender) {
                        // One more than are kept is lost, as it would be in the socket.
                        waiting.offer(new Question(sender, message));
                    }
                    failed = 0;
                } catch (IOException ex) {
                    failed++;
                    if (!running || failed >= MAX_FAILURES) {
                        return;
                    }
                    Thread.sleep(BACK_OFF.multipliedBy(failed));
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            close();
            connections.interrupt();
            answers.interrupt();
        }
    }

    /** Answers all the questions that wait together, so that they share one look at the senders. */
    private void answer() {
        try {
            while (running) {
                final List<Question> questions = new ArrayList<>();
                questions.add(waiting.take());
                waiting.drainTo(questions);
                answer(questions);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException ex) {
            // The socket is closed.
        } finally {
            close();
        }
    }

    private void answer(List<Question> questions) throws IOException {
        if (!(udp.getLocalAddress() instanceof InetSocketAddress receiver)) {
            return;
        }
        final Set<InetSocketAddress> admitted =
                senders.admitted(
                        questions.stream().map(Question::from).collect(Collectors.toSet()),
                        receiver);
        for (final Question each : questions) {
            final byte[] answer =
                    admitted.contains(each.from()) ? answer(ByteBuffer.wrap(each.message())) : null;
            if (answer != null) {
                try {
                    udp.send(ByteBuffer.wrap(answer), each.from());
                } catch (IOException ex) {
                    // This one's answer is lost, never the others'; its client asks again.
                }
            }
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
        try {
            udp.close();
        } catch (IOException ex) {
            // Nothing useful to do while shutting down.
        }
        try {
            tcp.close();
        } catch (IOException ex) {
            // The same.
        }
        open.forEach(NameResolver::quietly);
    }
}
