package org.fuin.porelo.app.task;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.jspecify.annotations.Nullable;

/**
 * Sends the lines an unattended run writes to its log while it runs, as the agent shows them, and
 * hands the same lines whole to what reads the run's tool calls.
 *
 * <p><strong>It never holds the run.</strong> The log is read on one thread and the lines are sent
 * on another, through a bounded queue: a caller that stops reading blocks only the sending thread,
 * and lines that do not fit are counted, not waited for. The log is read in bounded batches, each
 * formatted in parts well below an answer's limit, a line longer than {@link #MOST_LINE} is sent in
 * pieces cut at a code point, and a log that is a link is not read.
 *
 * <p><strong>Only what is shown is cut.</strong> A line's tool calls are read from the whole line,
 * once it ended. What a run writes is not trusted, so a line is held up to {@link #MOST_WHOLE}: one
 * that grows past it is given up and said to be missed, and is still shown in its pieces.
 *
 * <p><strong>No thread is interrupted.</strong> Either may be in a socket's write, and an
 * interrupted write closes the socket: the agent's, which formats the lines, or the caller's, which
 * still waits for the final reply. Both stop by a flag instead. While a run lasts the sender is the
 * only one writing to the caller; {@link #close} returns once it has stopped, so whatever the start
 * writes next is written alone.
 */
public final class RunFollower implements AutoCloseable {

    /** The most lines waiting to be sent; more are counted and dropped. */
    public static final int MOST_WAITING = 1000;

    /** The most bytes of one line sent; a longer one is sent in pieces. */
    public static final int MOST_LINE = 16 * 1024;

    /**
     * The most bytes of one line held whole: what one request to an agent takes. A longer line
     * cannot be sent to it, since none gets shorter when a request is written.
     */
    public static final int MOST_WHOLE = AdapterHttp.LARGEST;

    /** How long the end waits for the waiting lines to be sent before it drops the rest. */
    public static final Duration LAST_WAIT = Duration.ofSeconds(2);

    /** The most bytes read in one go, and four times the characters formatted in one call. */
    static final int MOST_BATCH = 512 * 1024;

    private static final int PIECE = 64 * 1024;

    /** Takes a run's lines whole. Neither method throws: the lines are still to be shown. */
    public interface WholeLines {

        /**
         * Takes lines that ended.
         *
         * @param lines The lines, in the order the run wrote them.
         */
        void read(List<String> lines);

        /** Is told, once a line, that a line is longer than {@link #MOST_WHOLE} and not handed. */
        void missed();
    }

    /** What one look at the log found: the pieces to show, and the lines that ended, whole. */
    private record Batch(List<String> pieces, List<String> whole) {}

    private final Path log;
    private final WholeLines wholeLines;
    private final Function<List<String>, List<@Nullable String>> formatting;
    private final Consumer<String> send;
    private final Duration poll;
    private final Duration lastWait;
    private final BlockingQueue<String> waiting = new ArrayBlockingQueue<>(MOST_WAITING);
    private final AtomicLong dropped = new AtomicLong();
    // Lines queued and not yet sent or dropped: the one the sender holds counts until it is sent.
    private final AtomicLong unsent = new AtomicLong();
    // Where a test holds the sender in a window it meets other threads in; nothing else sets them.
    volatile Runnable taken = () -> {};
    volatile Runnable idle = () -> {};
    private final ByteArrayOutputStream partial = new ByteArrayOutputStream();
    // The line being read, whole; replaced at its end, so a long one's memory is given back.
    private ByteArrayOutputStream held = new ByteArrayOutputStream();
    private boolean tooLong;
    private volatile boolean ending;
    private volatile boolean stopping;
    private long position;
    private final Thread reader;
    private final Thread sender;

    private RunFollower(
            final Path log,
            final WholeLines wholeLines,
            final Function<List<String>, List<@Nullable String>> formatting,
            final Consumer<String> send,
            final Duration poll,
            final Duration lastWait) {
        this.log = log;
        this.wholeLines = wholeLines;
        this.formatting = formatting;
        this.send = send;
        this.poll = poll;
        this.lastWait = lastWait;
        this.sender = Thread.ofVirtual().name("run-lines-send").unstarted(this::sending);
        this.reader = Thread.ofVirtual().name("run-lines-read").unstarted(this::following);
    }

    /**
     * Starts following a run's log.
     *
     * @param log The run's log, emptied before the run.
     * @param wholeLines What reads the lines whole, before they are shown.
     * @param formatting How the agent shows its lines, {@code null} for a line it hides.
     * @param send Where each line goes; may block.
     * @param poll How often the log is looked at.
     * @param lastWait How long the end waits for the waiting lines, {@link #LAST_WAIT} under the
     *     account's {@code machines} factor.
     * @return The follower, to close when the run ended.
     */
    public static RunFollower start(
            final Path log,
            final WholeLines wholeLines,
            final Function<List<String>, List<@Nullable String>> formatting,
            final Consumer<String> send,
            final Duration poll,
            final Duration lastWait) {
        final RunFollower follower =
                new RunFollower(log, wholeLines, formatting, send, poll, lastWait);
        follower.sender.start();
        follower.reader.start();
        return follower;
    }

    /**
     * Returns how many lines were not sent because the caller read too slowly.
     *
     * @return The count, final once {@link #close} returned.
     */
    public long dropped() {
        return dropped.get();
    }

    private void sending() {
        while (true) {
            final String line;
            try {
                line = waiting.poll(10, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
            if (line == null) {
                idle.run();
                // The reader's last lines are queued before it ends, so an empty queue looked at
                // after it ended is final; looked at before, it may not be.
                if (stopping || ending && !reader.isAlive() && waiting.isEmpty()) {
                    return;
                }
                continue;
            }
            taken.run();
            try {
                if (stopping) {
                    dropped.incrementAndGet();
                    return;
                }
                send.accept(line);
            } catch (RuntimeException ex) {
                // A caller gone: nothing more is sent, the run goes on.
                stopping = true;
            } finally {
                unsent.decrementAndGet();
            }
        }
    }

    private void following() {
        while (!ending) {
            read(false);
            try {
                Thread.sleep(poll.toMillis());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        // Once more, with the last line even without its end: the run was killed mid-line.
        read(true);
    }

    private void read(final boolean last) {
        boolean more = true;
        while (more) {
            final Batch batch = new Batch(new ArrayList<>(), new ArrayList<>());
            more = readBatch(batch);
            if (last && !more) {
                if (partial.size() > 0) {
                    batch.pieces().add(partial.toString(StandardCharsets.UTF_8));
                    partial.reset();
                }
                if (held.size() > 0) {
                    endWhole(batch.whole());
                }
            }
            parts(batch.whole()).forEach(wholeLines::read);
            queue(batch.pieces());
            // While the run lasts one batch a poll; at its end, all that is left, a batch at a
            // time.
            more = more && last;
        }
    }

    /** Reads at most {@link #MOST_BATCH} bytes; answers whether more is waiting. */
    private boolean readBatch(final Batch batch) {
        if (!Files.isRegularFile(log, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try (RandomAccessFile file = new RandomAccessFile(log.toFile(), "r")) {
            final long length = file.length();
            if (length < position) {
                // Emptied under the follower: start again from its beginning.
                position = 0;
                partial.reset();
                forgetWhole();
            }
            final byte[] piece = new byte[PIECE];
            long read = 0;
            while (position < length && read < MOST_BATCH) {
                file.seek(position);
                final int got = file.read(piece, 0, (int) Math.min(PIECE, length - position));
                if (got <= 0) {
                    break;
                }
                position += got;
                read += got;
                split(piece, got, batch);
            }
            return position < length;
        } catch (IOException ex) {
            // Looked at again on the next poll.
            return false;
        }
    }

    private void split(final byte[] piece, final int read, final Batch batch) {
        final List<String> lines = batch.pieces();
        int from = 0;
        for (int i = 0; i < read; i++) {
            final byte b = piece[i];
            if (b == '\n') {
                hold(piece, from, i);
                endWhole(batch.whole());
                from = i + 1;
                lines.add(partial.toString(StandardCharsets.UTF_8));
                partial.reset();
            } else {
                partial.write(b);
                if (partial.size() >= MOST_LINE) {
                    lines.add(cutAtCodePoint());
                }
            }
        }
        hold(piece, from, read);
    }

    /** Keeps more of the line being read, or gives the line up where it grows past the bound. */
    private void hold(final byte[] piece, final int from, final int to) {
        if (tooLong) {
            return;
        }
        if (to - from > MOST_WHOLE - held.size()) {
            forgetWhole();
            tooLong = true;
            wholeLines.missed();
            return;
        }
        held.write(piece, from, to - from);
    }

    private void endWhole(final List<String> whole) {
        if (!tooLong) {
            whole.add(held.toString(StandardCharsets.UTF_8));
        }
        forgetWhole();
    }

    private void forgetWhole() {
        held = new ByteArrayOutputStream();
        tooLong = false;
    }

    /** Takes the partial line up to its last whole code point, keeping the rest for the next. */
    private String cutAtCodePoint() {
        final byte[] bytes = partial.toByteArray();
        int start = bytes.length - 1;
        while (start > 0 && (bytes[start] & 0b1100_0000) == 0b1000_0000) {
            start--;
        }
        final int lead = bytes[start] & 0xff;
        final int width =
                lead < 0x80 ? 1 : lead >= 0xf0 ? 4 : lead >= 0xe0 ? 3 : lead >= 0xc0 ? 2 : 1;
        final int end = start + width <= bytes.length ? bytes.length : start;
        partial.reset();
        partial.write(bytes, end, bytes.length - end);
        return new String(Arrays.copyOf(bytes, end), StandardCharsets.UTF_8);
    }

    private void queue(final List<String> lines) {
        for (final List<String> part : parts(lines)) {
            List<@Nullable String> shown;
            try {
                shown = formatting.apply(part);
            } catch (RuntimeException ex) {
                // A formatter that fails shows nothing it would have hidden: the lines are counted
                // as not sent rather than sent as they are.
                dropped.addAndGet(part.size());
                continue;
            }
            for (final String line : shown) {
                if (line == null) {
                    continue;
                }
                unsent.incrementAndGet();
                if (stopping || !waiting.offer(line)) {
                    unsent.decrementAndGet();
                    dropped.incrementAndGet();
                }
            }
        }
    }

    /**
     * Splits lines into parts of at most a quarter of {@link #MOST_BATCH} characters, so one call
     * stays far below the limit of a request and an answer even escaped; a longer line is a part of
     * its own.
     *
     * @param lines The lines.
     * @return The parts, in order.
     */
    static List<List<String>> parts(final List<String> lines) {
        final List<List<String>> parts = new ArrayList<>();
        List<String> part = new ArrayList<>();
        long size = 0;
        for (final String line : lines) {
            if (!part.isEmpty() && size + line.length() > MOST_BATCH / 4) {
                parts.add(part);
                part = new ArrayList<>();
                size = 0;
            }
            part.add(line);
            size += line.length();
        }
        if (!part.isEmpty()) {
            parts.add(part);
        }
        return parts;
    }

    /**
     * Reads what the run wrote last, sends what waits within its last wait, drops the rest, and
     * returns once neither thread runs any more.
     *
     * <p>The sender may still be in one write to a caller that does not read; that write is waited
     * for, since the start's own final reply would wait for the same caller, and the two must not
     * write at once.
     */
    @Override
    public void close() {
        ending = true;
        try {
            reader.join();
            final long until = System.nanoTime() + lastWait.toNanos();
            // Not only the queue: a line the sender has taken is waited for until it is sent.
            while (unsent.get() > 0 && sender.isAlive() && System.nanoTime() < until) {
                TimeUnit.MILLISECONDS.sleep(10);
            }
            stopping = true;
            sender.join();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            dropped.addAndGet(waiting.size());
            waiting.clear();
        }
    }
}
