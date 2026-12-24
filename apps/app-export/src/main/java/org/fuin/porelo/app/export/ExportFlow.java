package org.fuin.porelo.app.export;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongSupplier;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.telemetry.SendAnswer;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * Sends one destination one signal, one batch a turn, and keeps how far it is.
 *
 * <p>A status about the content (400, 413) halves the batch until one line stands alone. That line
 * is only suspected, since a collector may answer so to everything: the lines behind it are tried
 * alone, and only once one of them was taken is each suspect sent once more and, refused again,
 * passed over. Without such a line nothing is passed over and all of it is tried again later.
 *
 * <p>A signal whose sends hold all there is needs none of this: whatever the collector refuses, the
 * next send goes out with the next line, and nothing moves until one was taken.
 *
 * @param <T> What a line becomes.
 */
final class ExportFlow<T> {

    /** The most lines of one request. */
    static final int BATCH = 100;

    /** How many lines refused alone in a row say that the collector refuses everything. */
    static final int SUSPECTS = 10;

    /** The most lines kept between two readings of the log. */
    static final int KEPT = 1000;

    /**
     * The longest one send may take: the next destination waits for it. {@code porelod}'s end does
     * not, since the pass runs on a daemon thread.
     */
    static final Duration SEND = Duration.ofSeconds(5);

    /** The first wait after a send that reached nobody; each one after it is twice as long. */
    static final Duration FIRST_WAIT = Duration.ofSeconds(5);

    /** The longest wait before the next try. */
    static final Duration LONGEST_WAIT = Duration.ofSeconds(60);

    private enum State {
        WAITING,
        SUSPECT,
        DONE
    }

    private static final class Item<T> {
        private final ExportLine<T> line;
        private State state = State.WAITING;

        Item(final ExportLine<T> line) {
            this.line = line;
        }
    }

    private final ExportDestination destination;

    private final EventLog log;

    private final Path file;

    private final ExportSignal<T> signal;

    private final ExportCollector collector;

    private final LimitFactors limits;

    private final LongSupplier nanos;

    private ExportProgress progress;

    private final Deque<Item<T>> items = new ArrayDeque<>();

    /** Lines behind the position that are done, so that reading the log anew sends none again. */
    private final Set<Long> over = new HashSet<>();

    /** The last line of a refused send that held all there is: the next goes with a line behind. */
    private long refusedTo;

    /** What is done once no item is left. */
    private ExportMark end = ExportMark.NONE;

    /** The log's size and time when all of it was read; {@code null} to read it again. */
    private @Nullable String read;

    private int size = BATCH;

    /** The last line of a batch refused for its content: full batches again from there on. */
    private long halvedTo;

    /** A line was taken behind the suspects, so the collector does take lines. */
    private boolean proven;

    private @Nullable Long due;

    private Duration pause = FIRST_WAIT;

    ExportFlow(
            final ExportDestination destination,
            final ExportProgress progress,
            final EventLog log,
            final Path file,
            final ExportSignal<T> signal,
            final ExportCollector collector,
            final LimitFactors limits,
            final LongSupplier nanos) {
        this.destination = destination;
        this.progress = progress;
        this.log = log;
        this.file = file;
        this.signal = signal;
        this.collector = collector;
        this.limits = limits;
        this.nanos = nanos;
    }

    /** How far it is, to be kept after each turn. */
    ExportProgress progress() {
        return progress;
    }

    /** Whether it waits before it tries again. */
    boolean waits() {
        return due != null && due - nanos.getAsLong() > 0;
    }

    /**
     * Sends one batch, if there is one and it is time.
     *
     * @return Whether there may be more to send at once.
     * @throws IOException The log cannot be read or no longer holds the line sent last.
     */
    boolean turn() throws IOException {
        if (waits() || items.isEmpty() && !read()) {
            return false;
        }
        final List<Item<T>> batch = next();
        if (batch.isEmpty()) {
            stop();
            return false;
        }
        final SendAnswer answer =
                signal.send(
                        collector,
                        destination,
                        progress,
                        batch.stream().map(item -> item.line.record()).toList(),
                        limits.services(SEND));
        return switch (answer) {
            case SendAnswer.Taken taken -> taken(batch, 0);
            // What is refused of a signal sent whole are its points, not lines.
            case SendAnswer.TakenInPart part ->
                    taken(
                            batch,
                            signal.whole()
                                    ? part.refused()
                                    : Math.min(part.refused(), batch.size()));
            case SendAnswer.NotTaken not -> {
                if (!Thread.currentThread().isInterrupted()) {
                    progress = progress.last(not.status(), not.message());
                    later(not.retryAfter());
                    if (signal.whole()) {
                        // The newest is enough.
                        items.clear();
                        read = null;
                    }
                }
                yield false;
            }
            case SendAnswer.Refused refused -> {
                progress = progress.last(refused.status(), refused.message());
                if (signal.whole()) {
                    refusedTo = batch.getLast().line.mark().number();
                } else if (refused.status() == 400 || refused.status() == 413) {
                    yield content(batch);
                }
                stop();
                yield false;
            }
        };
    }

    /**
     * Tries again only after the longest wait. What is done stays done; only what is not is read
     * and sent anew.
     */
    void stop() {
        if (!proven) {
            items.stream()
                    .filter(item -> item.state == State.DONE)
                    .forEach(item -> over.add(item.line.mark().number()));
            items.clear();
            read = null;
            size = BATCH;
            halvedTo = 0;
        }
        due = nanos.getAsLong() + limits.retryPause(LONGEST_WAIT).toNanos();
    }

    private void later(final @Nullable Duration asked) {
        final Duration wait = asked != null && asked.compareTo(pause) > 0 ? asked : pause;
        due = nanos.getAsLong() + limits.retryPause(shorter(wait, LONGEST_WAIT)).toNanos();
        pause = shorter(pause.multipliedBy(2), LONGEST_WAIT);
    }

    private static Duration shorter(final Duration one, final Duration other) {
        return one.compareTo(other) < 0 ? one : other;
    }

    /** Reads the log when it changed since all of it was read; whether there is a line to send. */
    private boolean read() throws IOException {
        final String now = stamp();
        if (now.equals(read)) {
            return false;
        }
        final ExportReading<T> reading =
                ExportReading.behind(log, destination, signal, progress.done());
        final List<ExportLine<T>> chosen = reading.chosen();
        if (chosen.isEmpty() || chosen.getLast().mark().number() <= refusedTo) {
            if (reading.stopped() != null) {
                throw new IOException(reading.stopped());
            }
            if (!chosen.isEmpty()) {
                read = now;
                return false;
            }
        }
        final boolean all = signal.whole() || chosen.size() <= KEPT;
        final List<ExportLine<T>> lines = all ? chosen : chosen.subList(0, KEPT);
        end = all ? reading.end() : lines.getLast().mark();
        read = all && reading.stopped() == null ? now : null;
        for (final ExportLine<T> line : lines) {
            final Item<T> item = new Item<>(line);
            item.state = over.contains(line.mark().number()) ? State.DONE : State.WAITING;
            items.add(item);
        }
        if (items.isEmpty()) {
            progress = progress.done(end);
        }
        return !items.isEmpty();
    }

    private String stamp() throws IOException {
        try {
            final BasicFileAttributes found = Files.readAttributes(file, BasicFileAttributes.class);
            return found.size() + " " + found.lastModifiedTime() + " " + found.fileKey();
        } catch (final NoSuchFileException ex) {
            return "none";
        }
    }

    private long suspects() {
        return items.stream().filter(item -> item.state == State.SUSPECT).count();
    }

    private List<Item<T>> next() {
        final long suspects = suspects();
        if (suspects == 0) {
            return items.stream()
                    .filter(item -> item.state == State.WAITING)
                    .limit(signal.whole() ? items.size() : size)
                    .toList();
        }
        if (!proven && suspects >= SUSPECTS) {
            return List.of();
        }
        final State wanted = proven ? State.SUSPECT : State.WAITING;
        return items.stream().filter(item -> item.state == wanted).limit(1).toList();
    }

    private boolean taken(final List<Item<T>> batch, final long refused) {
        pause = FIRST_WAIT;
        progress = progress.refused(refused);
        progress = signal.with(progress, batch.stream().map(item -> item.line.record()).toList());
        if (signal.whole() || refused < batch.size()) {
            progress = progress.sent(batch.getLast().line.mark().number());
            proven = proven || suspects() > 0;
        }
        batch.forEach(item -> item.state = State.DONE);
        settle();
        return true;
    }

    /** The collector refused what the batch holds. */
    private boolean content(final List<Item<T>> batch) {
        if (batch.size() > 1) {
            halvedTo = Math.max(halvedTo, batch.getLast().line.mark().number());
            size = batch.size() / 2;
        } else if (proven) {
            progress = progress.refused(1);
            batch.getFirst().state = State.DONE;
            settle();
        } else {
            batch.getFirst().state = State.SUSPECT;
        }
        return true;
    }

    /** Moves the position over every leading line that is done. */
    private void settle() {
        while (!items.isEmpty() && items.getFirst().state == State.DONE) {
            final ExportMark mark = items.removeFirst().line.mark();
            over.remove(mark.number());
            progress = progress.done(mark);
        }
        if (items.isEmpty()) {
            progress = progress.done(end);
        }
        final boolean passed = proven && suspects() == 0;
        if (passed || progress.done().number() >= halvedTo) {
            size = BATCH;
            halvedTo = 0;
        }
        proven = proven && !passed;
    }
}
