package org.fuin.porelo.build.api;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.wire.ChosenEnvironment;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkTimeoutException;
import org.jspecify.annotations.Nullable;

/**
 * One adapter executable as Porelo runs it: started on an owner-only socket, handshaken, asked, and
 * started again at the next question once its process has ended.
 *
 * <p>Shared by the build and the review client, so both start, bound and end an adapter alike. A
 * question is asked on a {@link Line}, a connection of its own to the one process: one question at
 * a time on each, and none waits for a question on another. A second caller of a line waits until
 * the first has its answer or has failed, and is then asked; that wait has no limit of its own, as
 * the call it waits for is bounded by its own limit. {@link #close()} does not wait, so an adapter
 * whose call hangs can still be ended; that call then fails as a broken connection, and a caller
 * waiting behind it is refused rather than starting the adapter again.
 *
 * <p>Until {@link #line()} is called there is the {@link #first()} line alone, and an answer that
 * breaks off there ends the process, which no other caller uses. From then on, for good, a break
 * closes the connection of its own line only. The process is started again only when it has ended,
 * or when it does not answer the handshake on a new connection.
 */
final class AdapterProcess implements AutoCloseable {

    /** What a client checks of a freshly started adapter before anything is asked of it. */
    @FunctionalInterface
    interface Handshake {

        /**
         * Checks the adapter, refusing one that speaks another contract.
         *
         * @param client The connection to it.
         * @throws BuildReaderException When it is refused.
         */
        void check(VarlinkClient client);
    }

    /** The most tokens remembered as lent, the most recently lent kept. */
    static final int MOST_LENT = 16;

    /** The most tokens of questions broken off that are kept beside them, the latest kept. */
    static final int MOST_BROKEN_OFF = 64;

    private final Path executable;

    private final Path socket;

    private final LimitFactors limits;

    private final Duration readyLimit;

    private final Duration callLimit;

    private final Duration endWait;

    private final Handshake handshake;

    /** Held while the process is started or replaced, never while a question is out. */
    private final ReentrantLock starting = new ReentrantLock();

    /** The process of the last start; replaced only under {@link #starting}. */
    private volatile Running running;

    /** How many starts failed; with {@link #failure}, written only under {@link #starting}. */
    private volatile int failures;

    private @Nullable BuildReaderException failure;

    /**
     * Set first by {@link #close()}: whoever starts or connects looks at it again afterwards, so
     * that no process and no connection outlives the close.
     */
    private volatile boolean closed;

    /** The line of the callers that open none. */
    private final Line first;

    /** The lines not closed, the first among them. */
    private final Set<Line> lines = ConcurrentHashMap.newKeySet();

    /** Guards {@link #shared}, so that no line is opened while a break ends the process. */
    private final Object sharing = new Object();

    /** Whether a line beside the first was ever opened; guarded by {@link #sharing}. */
    private boolean shared;

    /** The distinct tokens lent to the adapter, the oldest first; guarded by itself. */
    private final LinkedHashSet<String> lent = new LinkedHashSet<>();

    /** How many questions under way lend each token; guarded by {@link #lent}. */
    private final Map<String, Integer> underWay = new HashMap<>();

    /**
     * The tokens of questions that broke off, the oldest first, kept until the process is started
     * again: the adapter may still work on such a question, and write its token. At most {@link
     * #MOST_BROKEN_OFF}; guarded by {@link #lent}.
     */
    private final LinkedHashSet<String> brokenOff = new LinkedHashSet<>();

    /** The tokens of {@link #lent}, longest first, as the output's reader scrubs them. */
    private volatile List<String> scrubbed = List.of();

    /** Thrown when an answer in parts has more replies than its caller takes. */
    static final class TooManyReplies extends RuntimeException {

        private static final long serialVersionUID = 1L;

        TooManyReplies(final String method, final int mostReplies) {
            super("answered " + method + " with more than " + mostReplies + " replies");
        }
    }

    /** One start of the adapter's process. */
    private static final class Running {

        private final Process process;

        /** Set before it is killed, so that it never reads as alive again. */
        private volatile boolean given;

        Running(final Process process) {
            this.process = process;
        }

        boolean alive() {
            return !given && process.isAlive();
        }
    }

    /** A connection whose handshake is done, and the start of the process it leads to. */
    private record Connected(Running running, VarlinkClient client) {}

    /**
     * Starts an adapter and completes its handshake.
     *
     * @param executable The adapter.
     * @param socket Where it creates its socket; owner-only, since every call carries the token.
     * @param limits The factors its time limits follow.
     * @param handshake What is checked before it is asked anything.
     * @throws BuildReaderException When it does not start or the handshake refuses it.
     */
    AdapterProcess(
            final Path executable,
            final Path socket,
            final LimitFactors limits,
            final Handshake handshake) {
        this.executable = executable;
        this.socket = socket;
        this.limits = limits;
        this.readyLimit = InstalledBuildReader.readyLimit(limits);
        this.callLimit = InstalledBuildReader.callLimit(limits);
        this.endWait = InstalledBuildReader.endWait(limits);
        this.handshake = handshake;
        final Connected started = start();
        this.running = started.running();
        this.first = new Line(started);
        this.lines.add(first);
    }

    /**
     * Returns the line of the callers that open none.
     *
     * @return The line, the same at every call.
     */
    Line first() {
        return first;
    }

    /**
     * Opens a line beside the others. It connects at its first question.
     *
     * @return The line, to be closed by its caller; {@link #close()} closes it too.
     */
    Line line() {
        synchronized (sharing) {
            shared = true;
        }
        final Line line = new Line(null);
        lines.add(line);
        return line;
    }

    /** A connection of its own to the adapter's process, with one question at a time on it. */
    final class Line implements AutoCloseable {

        /**
         * Held across a question, from the check whether the line must connect again to the last
         * reply read; a {@link ReentrantLock}, since a caller may run on a virtual thread.
         */
        private final ReentrantLock asking = new ReentrantLock();

        /**
         * The connection, or {@code null} when the next question opens one. Written only under
         * {@link #asking}; read without it by {@link #close()}.
         */
        private volatile @Nullable Connected connected;

        /** Set first by {@link #close()}, and looked at again once a connection is opened. */
        private volatile boolean ended;

        private Line(final @Nullable Connected connected) {
            this.connected = connected;
        }

        /**
         * Asks one question, connecting first when the line has no connection, and starting the
         * adapter again when its process has ended or does not answer the handshake.
         *
         * @param method The fully qualified method.
         * @param parameters Its parameters.
         * @param token The token lent in them, or {@code null}: remembered, so that the adapter's
         *     output reaches the log without it.
         * @return The answer.
         * @throws BuildReaderException When the question was never sent: the adapter would not
         *     start again or could not be reached, or the line, opened by {@link
         *     AdapterProcess#line()}, was closed.
         * @throws VarlinkTimeoutException When it did not answer in time; the connection is closed.
         * @throws VarlinkException When the call failed: with an error name as the adapter
         *     answered, without one when the connection failed or the answer could not be read, the
         *     connection then closed, or when the adapter was closed before the first line asked.
         */
        Map<String, Object> call(
                final String method,
                final Map<String, Object> parameters,
                final @Nullable String token) {
            return ask(method, token, client -> client.call(method, parameters, callLimit));
        }

        /**
         * Asks one question with {@code more}, as {@link #call} asks, and collects its replies.
         *
         * @param method The fully qualified method.
         * @param parameters Its parameters.
         * @param token The token lent in them, or {@code null}, as {@link #call} takes it.
         * @param eachReply How long each reply may take, the first counted from sending the call.
         * @param total How long all replies may take together, looked at when one comes, or {@code
         *     null} for no limit.
         * @param mostReplies The most replies taken.
         * @return Every reply's parameters in order, the last the one that said no more follow.
         * @throws BuildReaderException As {@link #call}.
         * @throws TooManyReplies When a reply beyond {@code mostReplies} came; reading stopped
         *     there and the connection is closed, since the rest of the stream is unread on it.
         * @throws VarlinkTimeoutException When a reply did not come in time, or one came after
         *     {@code total}; the connection is closed.
         * @throws VarlinkException As {@link #call}.
         */
        List<Map<String, Object>> callMore(
                final String method,
                final Map<String, Object> parameters,
                final @Nullable String token,
                final Duration eachReply,
                final @Nullable Duration total,
                final int mostReplies) {
            return ask(
                    method,
                    token,
                    client -> {
                        final long since = System.nanoTime();
                        final List<Map<String, Object>> replies = new ArrayList<>();
                        client.callMore(
                                method,
                                parameters,
                                reply -> {
                                    if (total != null
                                            && System.nanoTime() - since > total.toNanos()) {
                                        throw new VarlinkTimeoutException(method, total);
                                    }
                                    if (replies.size() >= mostReplies) {
                                        throw new TooManyReplies(method, mostReplies);
                                    }
                                    replies.add(reply);
                                    return true;
                                },
                                eachReply);
                        return replies;
                    });
        }

        /** Puts one question to the adapter; a caller waits while another's on this line is out. */
        private <T> T ask(
                final String method,
                final @Nullable String token,
                final Function<VarlinkClient, T> question) {
            boolean left = false;
            lend(token);
            try {
                asking.lock();
                try {
                    final Connected asked = connect(method);
                    try {
                        return question.apply(asked.client());
                    } catch (VarlinkTimeoutException | TooManyReplies ex) {
                        left = true;
                        broken(asked);
                        throw ex;
                    } catch (VarlinkException ex) {
                        if (ex.getErrorName() == null) {
                            // The connection failed, not the question.
                            left = true;
                            broken(asked);
                        }
                        throw ex;
                    } catch (RuntimeException ex) {
                        // A frame that is no varlink answer, or a call cut short: what is left
                        // unread could be taken as the next question's answer.
                        left = true;
                        broken(asked);
                        throw new VarlinkException(
                                "the answer of " + method + " could not be read", ex);
                    }
                } finally {
                    asking.unlock();
                }
            } finally {
                returned(token, left);
            }
        }

        /** Returns this line's connection to the running process, opening one when needed. */
        private Connected connect(final String method) {
            refuseClosed(method);
            final Connected before = connected;
            if (before != null && before.running() == running && before.running().alive()) {
                return before;
            }
            if (before != null) {
                connected = null;
                closeQuietly(before.client());
            }
            final Connected now;
            try {
                now = open();
            } catch (BuildReaderException ex) {
                // A close while it connected reads as the close, not as what the close broke.
                refuseClosed(method);
                throw ex;
            }
            connected = now;
            if (closed || ended) {
                // The close may have looked before this connection was there.
                connected = null;
                closeQuietly(now.client());
                refuseClosed(method);
            }
            return now;
        }

        /** Refuses a question on a closed line or adapter, before it is sent. */
        private void refuseClosed(final String method) {
            if (!closed && !ended) {
                return;
            }
            if (this == first) {
                throw new VarlinkException(
                        "the adapter was closed before " + method + " was asked",
                        new IllegalStateException("closed"));
            }
            throw new BuildReaderException(
                    "The line to " + executable + " was closed before " + method + " was asked");
        }

        /**
         * Closes the connection an answer broke off on, so the next question opens a new one. While
         * the first line is the only one, the process is ended with it.
         */
        private void broken(final Connected asked) {
            connected = null;
            closeQuietly(asked.client());
            synchronized (sharing) {
                if (!shared) {
                    ended(asked.running());
                }
            }
        }

        /**
         * Closes this line's connection alone, without waiting: a question under way on it fails as
         * a broken connection, and a later one is refused.
         */
        @Override
        public void close() {
            ended = true;
            lines.remove(this);
            final Connected open = connected;
            if (open != null) {
                closeQuietly(open.client());
            }
        }
    }

    /**
     * Opens a connection to the running process and completes the handshake on it, starting the
     * process again when it has ended or leaves the handshake unanswered.
     */
    private Connected open() {
        BuildReaderException last = null;
        // Twice: another line may have started it again meanwhile.
        for (int attempt = 0; attempt < 2; attempt++) {
            final int failed = failures;
            final Running now = running;
            if (now.alive()) {
                VarlinkClient opened = null;
                try {
                    opened = new VarlinkClient(socket, readyLimit);
                    handshake.check(opened);
                    return new Connected(now, opened);
                } catch (RuntimeException ex) {
                    closeQuietly(opened);
                    last =
                            ex instanceof BuildReaderException reader
                                    ? reader
                                    : new BuildReaderException(
                                            executable
                                                    + " could not be reached: "
                                                    + ex.getMessage(),
                                            ex);
                    if (Thread.currentThread().isInterrupted()
                            || (!unanswered(ex) && !endsSoon(now))) {
                        // This caller's fault, or a refusal: other lines may be at work in it.
                        throw last;
                    }
                }
            }
            final Connected again = startAgain(now, failed);
            if (again != null) {
                return again;
            }
        }
        throw last != null
                ? last
                : new BuildReaderException(executable + " ended again before it was asked");
    }

    /** Tells whether a connection or its handshake failed because no answer came in time. */
    private static boolean unanswered(final Throwable failure) {
        for (Throwable each = failure; each != null; each = each.getCause()) {
            if (each instanceof VarlinkTimeoutException || each instanceof SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }

    /** Tells whether a process whose connection broke is ending, waiting for it a moment. */
    private boolean endsSoon(final Running now) {
        try {
            return !now.alive() || now.process.waitFor(endWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Ends a process and starts the adapter again, once for all lines that found it gone.
     *
     * @param gone The start that ended or does not answer.
     * @param failed How many starts had failed when the caller found that.
     * @return The new process's first connection, or {@code null} when another line started it.
     * @throws BuildReaderException When it does not start, also for each line that waited
     *     meanwhile.
     */
    private @Nullable Connected startAgain(final Running gone, final int failed) {
        starting.lock();
        try {
            if (closed) {
                throw new BuildReaderException(executable + " was closed");
            }
            if (running != gone) {
                return null;
            }
            final BuildReaderException before = failure;
            if (failures != failed && before != null) {
                throw new BuildReaderException(String.valueOf(before.getMessage()), before);
            }
            ended(gone);
            final Connected again;
            try {
                again = start();
            } catch (BuildReaderException ex) {
                failure = ex;
                failures = failed + 1;
                throw ex;
            }
            forgetBrokenOff();
            running = again.running();
            if (closed) {
                // Closed while it started: the close ended the process before this one.
                closeQuietly(again.client());
                ended(again.running());
                deleteSocket();
                throw new BuildReaderException(executable + " was closed");
            }
            return again;
        } finally {
            starting.unlock();
        }
    }

    /**
     * Remembers a token a question lends, until {@link #returned} at least.
     *
     * @param token The token, or {@code null} for none.
     */
    private void lend(final @Nullable String token) {
        if (token == null || token.isEmpty()) {
            return;
        }
        synchronized (lent) {
            underWay.merge(token, 1, Integer::sum);
            remember(token);
        }
    }

    /**
     * Ends a question's hold on its token, which stays among the most recently lent.
     *
     * @param token The token, or {@code null} for none.
     * @param left Whether the question broke off, so the adapter may still work on it.
     */
    private void returned(final @Nullable String token, final boolean left) {
        if (token == null || token.isEmpty()) {
            return;
        }
        synchronized (lent) {
            underWay.computeIfPresent(token, (each, count) -> count == 1 ? null : count - 1);
            if (left) {
                brokenOff.remove(token);
                brokenOff.add(token);
                if (brokenOff.size() > MOST_BROKEN_OFF) {
                    brokenOff.remove(brokenOff.iterator().next());
                }
            }
            remember(token);
        }
    }

    /** Forgets which questions broke off: the process that may work on them has ended. */
    private void forgetBrokenOff() {
        synchronized (lent) {
            brokenOff.clear();
        }
    }

    /**
     * Puts a token among the most recently lent and forgets the oldest beyond {@link #MOST_LENT},
     * never counting one in use; with {@link #lent} held.
     */
    private void remember(final String token) {
        lent.remove(token);
        lent.add(token);
        final List<String> free = new ArrayList<>(lent);
        free.removeIf(each -> underWay.containsKey(each) || brokenOff.contains(each));
        for (int n = 0; n < free.size() - MOST_LENT; n++) {
            lent.remove(free.get(n));
        }
        final List<String> longestFirst = new ArrayList<>(lent);
        longestFirst.sort(Comparator.comparingInt(String::length).reversed());
        scrubbed = List.copyOf(longestFirst);
    }

    @Override
    public void close() {
        closed = true;
        final Process process = running.process;
        for (final Line each : lines) {
            each.close();
        }
        process.destroy();
        try {
            if (!process.waitFor(endWait.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
        deleteSocket();
    }

    private void deleteSocket() {
        try {
            Files.deleteIfExists(socket);
        } catch (IOException ex) {
            // The socket is this adapter's alone, in a directory that goes with the task.
        }
    }

    /** Ends one start of the process for good. */
    private void ended(final Running ending) {
        ending.given = true;
        ended(ending.process);
    }

    /**
     * Returns a time limit as a person reads it.
     *
     * @param limit The limit.
     * @return Such as {@code 1.5 seconds}.
     */
    static String seconds(final Duration limit) {
        return java.math.BigDecimal.valueOf(limit.toMillis(), 3)
                        .stripTrailingZeros()
                        .toPlainString()
                + " seconds";
    }

    /** Starts the adapter, waits for it to listen, and completes the handshake. */
    private Connected start() {
        final Process process;
        try {
            Files.deleteIfExists(socket);
            final ProcessBuilder builder =
                    new ProcessBuilder(InstalledBuildReader.command(executable, socket, limits));
            builder.environment().clear();
            builder.environment().putAll(ChosenEnvironment.base(System.getenv()));
            process = builder.redirectErrorStream(true).start();
        } catch (IOException ex) {
            throw new BuildReaderException(
                    "Cannot start " + executable + ": " + ex.getMessage(), ex);
        }
        VarlinkClient opened = null;
        try {
            awaitReady(process);
            opened = new VarlinkClient(socket, limits);
            handshake.check(opened);
            return new Connected(new Running(process), opened);
        } catch (RuntimeException ex) {
            ended(process);
            closeQuietly(opened);
            try {
                Files.deleteIfExists(socket);
            } catch (IOException cleanup) {
                ex.addSuppressed(cleanup);
            }
            throw ex instanceof BuildReaderException reader
                    ? reader
                    : new BuildReaderException(
                            executable + " failed to start: " + ex.getMessage(), ex);
        }
    }

    /**
     * Waits for the ready line the adapter prints once its socket listens; whatever it said instead
     * is the reason.
     */
    private void awaitReady(final Process process) {
        final BufferedReader reader =
                new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
        final String said =
                bounded(
                        process,
                        () -> {
                            final StringBuilder lines = new StringBuilder();
                            try {
                                String line;
                                while ((line = reader.readLine()) != null) {
                                    if (line.startsWith("ready ")) {
                                        AdapterOutput.start(
                                                String.valueOf(executable.getFileName()),
                                                reader,
                                                () -> scrubbed);
                                        return null;
                                    }
                                    lines.append(lines.isEmpty() ? "" : "; ").append(line.strip());
                                }
                            } catch (IOException ex) {
                                lines.append(ex.getMessage());
                            }
                            return lines.toString();
                        },
                        readyLimit);
        if (said != null) {
            throw new BuildReaderException(
                    executable
                            + " exited without becoming ready"
                            + (said.isEmpty() ? "" : ", saying: " + said));
        }
    }

    /** Runs a step that is no varlink call within a limit: reading the ready line waits without. */
    private <T> T bounded(final Process process, final Supplier<T> step, final Duration limit) {
        final ExecutorService runner =
                Executors.newSingleThreadExecutor(
                        task -> {
                            final Thread thread = new Thread(task, "porelo-build-reader-call");
                            thread.setDaemon(true);
                            return thread;
                        });
        try {
            return runner.submit(step::get).get(limit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            process.destroyForcibly();
            throw new BuildReaderException(
                    executable + " did not answer within " + seconds(limit), ex);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new BuildReaderException(executable + " failed: " + ex.getCause(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BuildReaderException("Interrupted while asking " + executable, ex);
        } finally {
            runner.shutdownNow();
        }
    }

    /** Ends an adapter's process and waits for it, so that it reads as ended at once. */
    private void ended(final Process process) {
        process.destroyForcibly();
        try {
            process.waitFor(endWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static void closeQuietly(final @Nullable VarlinkClient client) {
        if (client != null) {
            try {
                client.close();
            } catch (IOException ex) {
                // Closing a connection to an adapter that is being ended.
            }
        }
    }
}
