package org.fuin.porelo.app.task;

import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.jspecify.annotations.Nullable;

/**
 * Reads the repositories of one start several at once, and hands what came of each to the calling
 * thread in the order asked: only that thread prints, judges and counts.
 */
final class RepositoryReads {

    /** How many are read at once: an ssh server left as it comes refuses from ten waiting on. */
    static final int AT_ONCE = 6;

    private RepositoryReads() {}

    /**
     * Reads one repository, on a thread beside the start's.
     *
     * @param <T> What comes of it.
     */
    @FunctionalInterface
    interface Reader<T> {

        /**
         * Reads.
         *
         * @param name The repository's name.
         * @return What came of it, a failure too.
         */
        T read(String name);
    }

    /**
     * Takes what came of one repository, on the start's own thread.
     *
     * @param <T> What comes of it.
     */
    @FunctionalInterface
    interface Taker<T> {

        /**
         * Takes it, once those before it were taken.
         *
         * @param name The repository's name.
         * @param result What came of it.
         * @return Whether the start goes on.
         * @throws IOException When the start must end here.
         */
        boolean take(String name, T result) throws IOException;
    }

    /** What one thread left behind. */
    private record Ended<T>(
            String name, @Nullable T result, @Nullable Throwable failure, Duration took) {}

    /**
     * Reads every repository. When it returns or throws, no thread of it runs any more.
     *
     * @param <T> What comes of one.
     * @param names The repositories, each once and in order.
     * @param reader Reads one.
     * @param taker Takes what came of each; at its first {@code false} no further one begins.
     * @param count Who is told how many ended; never for a single one.
     * @throws IOException When the taker ends the start.
     * @throws CalledOff When this thread was interrupted, which it stays.
     */
    static <T> void run(
            final List<String> names,
            final Reader<T> reader,
            final Taker<T> taker,
            final WorkspaceSetup.RepositoryCount count)
            throws IOException {
        if (names.isEmpty()) {
            return;
        }
        final boolean counting = names.size() > 1;
        if (counting) {
            count.reading(names);
            count.counted(0, names.size(), null);
        }
        final BlockingQueue<Ended<T>> ended = new LinkedBlockingQueue<>();
        final ExecutorService workers =
                Executors.newFixedThreadPool(
                        Math.min(AT_ONCE, names.size()),
                        RunningTelemetry.carrying(
                                Thread.ofPlatform()
                                        .daemon(true)
                                        .name("repository-read-", 0)
                                        .factory()));
        final Admission admission = new Admission();
        try {
            names.forEach(
                    name ->
                            workers.execute(
                                    () -> {
                                        if (admission.open()) {
                                            ended.add(one(name, reader));
                                        }
                                    }));
            final Map<String, Ended<T>> waiting = new HashMap<>();
            int taken = 0;
            for (int done = 1; done <= names.size(); done++) {
                final Ended<T> last = ended.take();
                if (counting) {
                    count.counted(
                            done,
                            names.size(),
                            new org.fuin.porelo.app.model.StartSteps.Fetched(
                                    last.name(), last.took()));
                }
                waiting.put(last.name(), last);
                while (taken < names.size()) {
                    final Ended<T> next = waiting.remove(names.get(taken));
                    if (next == null) {
                        break;
                    }
                    taken++;
                    if (!admission.taken(taker, next.name(), resultOf(next))) {
                        return;
                    }
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new CalledOff(ex);
        } finally {
            admission.close();
            end(workers);
        }
    }

    /**
     * Whether a further repository may begin: none does while one is judged, or once one ended it.
     */
    private static final class Admission {

        private boolean closed;

        synchronized boolean open() {
            return !closed;
        }

        synchronized void close() {
            closed = true;
        }

        synchronized <T> boolean taken(final Taker<T> taker, final String name, final T result)
                throws IOException {
            boolean goesOn = false;
            try {
                goesOn = taker.take(name, result);
                return goesOn;
            } finally {
                closed |= !goesOn;
            }
        }
    }

    private static <T> Ended<T> one(final String name, final Reader<T> reader) {
        final long begun = System.nanoTime();
        T result = null;
        Throwable failure = null;
        try {
            result = reader.read(name);
        } catch (RuntimeException | Error ex) {
            // Handed over: a thread that ended in silence would be waited for without end.
            failure = ex;
        }
        return new Ended<>(name, result, failure, Duration.ofNanos(System.nanoTime() - begun));
    }

    private static <T> T resultOf(final Ended<T> ended) {
        final T result = ended.result();
        if (result == null) {
            throw new IllegalStateException(
                    "reading repository '" + ended.name() + "' failed", ended.failure());
        }
        return result;
    }

    /** Stops what still runs and waits for it, its git included; an interrupt is kept for after. */
    private static void end(final ExecutorService workers) {
        workers.shutdownNow();
        boolean interrupted = false;
        boolean over = false;
        while (!over) {
            try {
                over = workers.awaitTermination(1, TimeUnit.MINUTES);
            } catch (InterruptedException ex) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
