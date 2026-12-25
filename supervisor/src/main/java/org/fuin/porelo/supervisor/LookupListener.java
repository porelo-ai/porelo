package org.fuin.porelo.supervisor;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Semaphore;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * Takes name lookups, one question for each connection: the question ends with the end of the
 * stream, the answer is one write, and the connection is closed.
 *
 * <p>Whoever connects is looked up for all the connections that wait at once, in one reading, and
 * another account's are closed unread before anything waits for a place. So as many of them as
 * there are keep the task's own from being answered no longer than that reading takes.
 *
 * <p>One thread takes the connections and one answers them all: neither a thread for each, which
 * the bound on the program's threads would not allow, nor a virtual one, whose wake-up a native
 * program can lose as it starts.
 */
final class LookupListener implements Runnable, AutoCloseable {

    /** How many connections being answered are open at once; the next wait for a free place. */
    static final int MAX_OPEN = 1024;

    /** How many connections are taken together at most, before who they are is looked up. */
    static final int MAX_TAKEN = 1024;

    /** The longest question, in bytes. */
    static final int LONGEST = 4096;

    private final Acceptor acceptor;

    private final Function<ByteBuffer, byte @Nullable []> answers;

    private final Duration limit;

    /** How long the answering waits at most before it looks at the time and at an end again. */
    private final Duration look;

    private final Semaphore places = new Semaphore(MAX_OPEN);

    /** Those that got a place and are not read from yet. */
    private final Queue<Lookup> admitted = new ConcurrentLinkedQueue<>();

    /** Every connection with a place, so that an end closes them all. */
    private final Set<SocketChannel> open = ConcurrentHashMap.newKeySet();

    private volatile boolean running = true;

    /**
     * Constructor.
     *
     * @param listener The bound listener, which this closes.
     * @param askers Whose lookups are answered.
     * @param answers Makes the answer to a question, or {@code null} for what gets none.
     * @param limit How long one connection has in all, from its place to its answer written.
     */
    LookupListener(
            ServerSocketChannel listener,
            NameResolver.Askers askers,
            Function<ByteBuffer, byte @Nullable []> answers,
            Duration limit) {
        this.answers = answers;
        this.limit = limit;
        final Duration part = limit.dividedBy(5);
        this.look = part.compareTo(Duration.ofSeconds(1)) > 0 ? Duration.ofSeconds(1) : part;
        this.acceptor = new Acceptor(listener, askers::admitted, MAX_TAKEN, places, look);
    }

    /** One connection with a place, what it has asked so far, and when its time is over. */
    private record Lookup(SocketChannel client, ByteBuffer question, long deadline) {}

    /** Answers until it is closed, or until the listener keeps failing. */
    @Override
    public void run() {
        try (Selector selector = Selector.open()) {
            final Thread answering =
                    Thread.ofPlatform()
                            .name("porelo-lookups-answer")
                            .daemon(true)
                            .start(() -> answer(selector));
            try {
                acceptor.accept(client -> begin(selector, client));
            } finally {
                close();
                answering.interrupt();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException ex) {
            // No connection could be waited for at all, so whoever runs this sees it end.
        } finally {
            close();
        }
    }

    /** Hands a connection that got a place to the thread that answers. */
    private void begin(Selector selector, SocketChannel client) {
        open.add(client);
        if (!running) {
            // Its end may have closed the others before this one was among them.
            end(client);
            return;
        }
        admitted.add(
                new Lookup(
                        client,
                        ByteBuffer.allocate(LONGEST + 1),
                        System.nanoTime() + limit.toNanos()));
        selector.wakeup();
    }

    private void answer(Selector selector) {
        try {
            long looked = System.nanoTime();
            while (running) {
                selector.select(this::read, Math.max(1, look.toMillis()));
                for (Lookup each = admitted.poll(); each != null; each = admitted.poll()) {
                    register(selector, each);
                }
                if (System.nanoTime() - looked >= look.toNanos()) {
                    looked = System.nanoTime();
                    selector.keys().forEach(LookupListener.this::endLate);
                }
            }
        } catch (IOException | RuntimeException ex) {
            // Closed, or nothing can be waited for any more: the program ends with it.
        } finally {
            close();
        }
    }

    private void register(Selector selector, Lookup lookup) {
        try {
            lookup.client().configureBlocking(false);
            lookup.client().register(selector, SelectionKey.OP_READ, lookup);
        } catch (IOException ex) {
            done(lookup);
        }
    }

    private void endLate(SelectionKey key) {
        if (key.isValid()
                && key.attachment() instanceof Lookup lookup
                && System.nanoTime() - lookup.deadline() > 0) {
            done(lookup);
        }
    }

    private void read(SelectionKey key) {
        if (key.attachment() instanceof Lookup lookup && !goesOn(lookup)) {
            done(lookup);
        }
    }

    /** Reads what arrived and answers a question that ended; says whether more may follow. */
    private boolean goesOn(Lookup lookup) {
        final ByteBuffer question = lookup.question();
        try {
            if (lookup.client().read(question) >= 0) {
                // Full, it is longer than any question is.
                return question.hasRemaining();
            }
            final byte[] answer = answers.apply(question.flip());
            if (answer != null) {
                // Once and whole: the task's forwarder makes one datagram of what it reads at once.
                // It fits, since nothing else was ever written to this connection.
                lookup.client().write(ByteBuffer.wrap(answer));
            }
        } catch (IOException | RuntimeException ex) {
            // This one is lost, never the others'; its client asks again.
        }
        return false;
    }

    private void done(Lookup lookup) {
        end(lookup.client());
        places.release();
    }

    private void end(SocketChannel client) {
        open.remove(client);
        Acceptor.quietly(client);
    }

    /** Stops answering and closes every connection. */
    @Override
    public void close() {
        running = false;
        acceptor.close();
        open.forEach(Acceptor::quietly);
    }
}
