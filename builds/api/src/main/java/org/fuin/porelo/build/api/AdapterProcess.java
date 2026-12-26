package org.fuin.porelo.build.api;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ClientTracer;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.wire.BoundedCommand;
import org.fuin.porelo.wire.ChosenEnvironment;
import org.fuin.porelo.wire.HostSystem;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.ProcessGroup;
import org.fuin.porelo.wire.ProgramWriters;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.jspecify.annotations.Nullable;

/**
 * One adapter executable as Porelo runs it: started on an owner-only socket, handshaken, asked, and
 * started again at the next question once its process has ended.
 *
 * <p>Shared by the build and the review client, so both start, bound and end an adapter alike. A
 * question is asked on a {@link Line}, a connection of its own to the one process: one question at
 * a time on each, and none waits for a question on another. A second caller of a line waits until
 * the first has its answer or has failed, and is then asked; that wait has no limit of its own, as
 * the question it waits for sets its own. {@link #close()} does not wait, so an adapter whose call
 * hangs can still be ended; that call then fails as a broken connection, and a caller waiting
 * behind it is refused rather than starting the adapter again.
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
         * @throws CallFailedException When it gave no whole answer.
         */
        void check(HttpClient client) throws CallFailedException;
    }

    /** The most tokens remembered as lent, the most recently lent kept. */
    static final int MOST_LENT = 16;

    /** The most tokens of questions broken off that are kept beside them, the latest kept. */
    static final int MOST_BROKEN_OFF = 64;

    private final Path executable;

    private final Path socket;

    private final LimitFactors limits;

    private final Duration readyLimit;

    private final Duration endWait;

    private final @Nullable ClientTracer tracer;

    private final Handshake handshake;

    private final Guard guard;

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

    /**
     * A question that ended neither in its answer nor in a failure of its call: an answer it could
     * not read, or a fault of its own.
     */
    static final class QuestionBroke extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final RuntimeException thrown;

        QuestionBroke(final RuntimeException thrown) {
            super(thrown);
            this.thrown = thrown;
        }

        RuntimeException thrown() {
            return thrown;
        }
    }

    /**
     * What guards each start, which differs between the systems.
     *
     * @param writers Says before every start why the adapter may not be started, since others could
     *     have changed it since the last one, or {@code null}.
     * @param group Ends the group a process leads, by its id; {@code null} where it leads none.
     */
    record Guard(Function<Path, @Nullable String> writers, @Nullable LongConsumer group) {

        /** Linux checks an adapter where it is found; a job of Windows ends what a process left. */
        static Guard here() {
            return switch (HostSystem.current()) {
                case LINUX -> new Guard(executable -> null, null);
                case MACOS -> new Guard(ProgramWriters::refusal, ProcessGroup::end);
                case WINDOWS -> new Guard(ProgramWriters::refusal, null);
            };
        }
    }

    /** One start of the adapter's process. */
    private static final class Running {

        private final Process process;

        /** Set before it is killed, so that it never reads as alive again. */
        private volatile boolean given;

        /**
         * Done once the group the process led is ended. That happens when the process ends and
         * never again: later its id may lead another program's group.
         */
        private final CompletableFuture<Void> groupEnded;

        Running(final Process process, final @Nullable LongConsumer group) {
            this.process = process;
            this.groupEnded =
                    group == null
                            ? CompletableFuture.completedFuture(null)
                            : process.onExit().thenRun(() -> group.accept(process.pid()));
        }

        boolean alive() {
            return !given && process.isAlive();
        }
    }

    /** A connection whose handshake is done, and the start of the process it leads to. */
    private record Connected(Running running, HttpClient client) {}

    /**
     * Starts an adapter and completes its handshake.
     *
     * @param executable The adapter.
     * @param socket Where it creates its socket; owner-only, since every call carries the token.
     * @param limits The factors its time limits follow.
     * @param tracer Asked at each call; {@code null} for none.
     * @param handshake What is checked before it is asked anything.
     * @throws BuildReaderException When it does not start or the handshake refuses it.
     */
    AdapterProcess(
            final Path executable,
            final Path socket,
            final LimitFactors limits,
            final @Nullable ClientTracer tracer,
            final Handshake handshake) {
        this(executable, socket, limits, tracer, handshake, Guard.here());
    }

    /** Takes what guards a start, for a test. */
    AdapterProcess(
            final Path executable,
            final Path socket,
            final LimitFactors limits,
            final @Nullable ClientTracer tracer,
            final Handshake handshake,
            final Guard guard) {
        this.guard = guard;
        this.tracer = tracer;
        this.executable = executable;
        this.socket = socket;
        this.limits = limits;
        this.readyLimit = InstalledBuildReader.readyLimit(limits);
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
         * adapter again when its process has ended or does not answer the handshake. A caller waits
         * while another's question on this line is out. After an error the adapter answered the
         * connection is kept; after any other failure it is closed.
         *
         * @param <T> What the question gives.
         * @param token The token lent in the question, or {@code null}: remembered, so that the
         *     adapter's output reaches the log without it.
         * @param question The question.
         * @return What it gave.
         * @throws BuildReaderException When the question was never asked: the adapter would not
         *     start again or could not be reached, or the line or the adapter was closed.
         * @throws ContractException When the adapter answered an error.
         * @throws CallFailedException When no whole answer came.
         * @throws QuestionBroke When the question threw anything else.
         */
        <T> T asked(final @Nullable String token, final InstalledService.Question<T> question)
                throws CallFailedException {
            boolean left = false;
            lend(token);
            try {
                asking.lock();
                try {
                    final Connected asked = connect();
                    boolean whole = false;
                    left = true;
                    try {
                        final T answer = question.ask(asked.client());
                        whole = true;
                        left = false;
                        return answer;
                    } catch (ContractException ex) {
                        whole = true;
                        left = false;
                        throw ex;
                    } catch (CallFailedException ex) {
                        left = ex.written();
                        throw ex;
                    } catch (RuntimeException ex) {
                        throw new QuestionBroke(ex);
                    } finally {
                        // What is left unread could be taken as the next question's answer.
                        if (!whole) {
                            broken(asked);
                        }
                    }
                } finally {
                    asking.unlock();
                }
            } finally {
                returned(token, left);
            }
        }

        /** Returns this line's connection to the running process, opening one when needed. */
        private Connected connect() {
            refuseClosed();
            final Connected before = connected;
            if (before != null && before.running() == running && before.running().alive()) {
                return before;
            }
            if (before != null) {
                connected = null;
                before.client().close();
            }
            final Connected now;
            try {
                now = open();
            } catch (BuildReaderException ex) {
                // A close while it connected reads as the close, not as what the close broke.
                refuseClosed();
                throw ex;
            }
            connected = now;
            if (closed || ended) {
                // The close may have looked before this connection was there.
                connected = null;
                now.client().close();
                refuseClosed();
            }
            return now;
        }

        /** Refuses a question on a closed line or adapter, before it is sent. */
        private void refuseClosed() {
            if (closed || ended) {
                throw new BuildReaderException(
                        "The line to " + executable + " was closed before the question was asked");
            }
        }

        /**
         * Closes the connection an answer broke off on, so the next question opens a new one. While
         * the first line is the only one, the process is ended with it.
         */
        private void broken(final Connected asked) {
            connected = null;
            asked.client().close();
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
                open.client().close();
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
                final long since = System.nanoTime();
                final HttpClient opened = client(now, readyLimit);
                try {
                    handshake.check(opened);
                    return new Connected(now, opened);
                } catch (CallFailedException | RuntimeException ex) {
                    opened.close();
                    last =
                            ex instanceof BuildReaderException reader
                                    ? reader
                                    : new BuildReaderException(
                                            executable
                                                    + " could not be reached: "
                                                    + ex.getMessage(),
                                            ex,
                                            AskedFailures.noAnswer(ex));
                    if (Thread.currentThread().isInterrupted()
                            || (!unanswered(ex, since) && !endsSoon(now))) {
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

    /**
     * Makes a client that connects at its first call. It opens no connection once its start of the
     * process has ended: the socket may then lead to another start, which was not checked.
     */
    private HttpClient client(final Running start, final Duration connectWithin) {
        return AdapterHttp.client(
                new HttpClient.Settings(
                        socket,
                        connectWithin,
                        channel -> {
                            if (!start.alive()) {
                                throw new IllegalStateException("the adapter has ended");
                            }
                        }),
                tracer);
    }

    /**
     * Tells whether a connection or its handshake failed because no answer came in time. A connect
     * that took as long as it may says no more than that nothing answered, so its time is read.
     */
    private boolean unanswered(final Throwable failure, final long since) {
        if (System.nanoTime() - since >= readyLimit.toNanos()) {
            return true;
        }
        for (Throwable each = failure; each != null; each = each.getCause()) {
            if (each instanceof CallFailedException failed && late(failed)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Tells whether a call failed at one of its time limits.
     *
     * @param failure The failure.
     * @return Whether its answer came too late.
     */
    static boolean late(final CallFailedException failure) {
        return failure.why() == CallFailedException.Why.ANSWER_DEADLINE
                || failure.why() == CallFailedException.Why.WHOLE_DEADLINE;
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
                throw new BuildReaderException(
                        String.valueOf(before.getMessage()), before, before.unanswered());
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
                again.client().close();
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
        final Running last = running;
        final Process process = last.process;
        for (final Line each : lines) {
            each.close();
        }
        process.destroy();
        try {
            process.waitFor(endWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        ended(last);
        deleteSocket();
    }

    private void deleteSocket() {
        removed(socket, endWait);
    }

    /**
     * Removes a file or an empty directory of an adapter that was ended, trying again for a moment,
     * since Windows holds a file until its last process is gone. One that stays is logged.
     *
     * @param file What to remove.
     * @param within How long to try.
     */
    static void removed(final Path file, final Duration within) {
        final long deadline = System.nanoTime() + within.toNanos();
        while (true) {
            try {
                Files.deleteIfExists(file);
                return;
            } catch (IOException ex) {
                if (System.nanoTime() >= deadline || !paused()) {
                    AdapterOutput.warn("An adapter left " + file + ": " + ex);
                    return;
                }
            }
        }
    }

    private static boolean paused() {
        try {
            Thread.sleep(50);
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** On macOS the adapter leads a group of its own, which is ended with it. */
    private List<String> command(final List<String> adapter) {
        return guard.group() != null ? ProcessGroup.leading(adapter) : adapter;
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
        final String refusal = guard.writers().apply(executable);
        if (refusal != null) {
            throw new BuildReaderException(refusal);
        }
        final Process process;
        try {
            Files.deleteIfExists(socket);
            final ProcessBuilder builder =
                    new ProcessBuilder(
                            BoundedCommand.toHold(
                                    BoundedCommand.ADAPTER,
                                    command(
                                            InstalledBuildReader.command(
                                                    executable, socket, limits))));
            builder.environment().clear();
            builder.environment().putAll(ChosenEnvironment.base(System.getenv()));
            process =
                    BoundedCommand.held(
                            BoundedCommand.ADAPTER, builder.redirectErrorStream(true).start());
        } catch (IOException ex) {
            throw new BuildReaderException(
                    "Cannot start " + executable + ": " + ex.getMessage(), ex);
        }
        final Running started = new Running(process, guard.group());
        HttpClient opened = null;
        try {
            awaitReady(process);
            opened = client(started, limits.call());
            handshake.check(opened);
            return new Connected(started, opened);
        } catch (CallFailedException | RuntimeException ex) {
            ended(started);
            if (opened != null) {
                opened.close();
            }
            deleteSocket();
            throw ex instanceof BuildReaderException reader
                    ? reader
                    : new BuildReaderException(
                            executable + " failed to start: " + ex.getMessage(),
                            ex,
                            AskedFailures.noAnswer(ex));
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
                            + (BoundedCommand.exhausted(said)
                                    ? " " + BoundedCommand.reached(BoundedCommand.ADAPTER)
                                    : " exited without becoming ready")
                            + (said.isEmpty() ? "" : ", saying: " + said));
        }
    }

    /** Runs a step that is no call within a limit: reading the ready line waits without. */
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
                    executable + " did not answer within " + seconds(limit), ex, true);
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

    /**
     * Ends one start of the process for good and waits for it and the end of its group, so that it
     * reads as ended at once.
     */
    private void ended(final Running ending) {
        ending.given = true;
        ending.process.destroyForcibly();
        try {
            if (!ending.process.waitFor(endWait.toMillis(), TimeUnit.MILLISECONDS)) {
                AdapterOutput.warn(executable + " did not end within " + seconds(endWait));
                return;
            }
            ending.groupEnded.get(endWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException | ExecutionException ex) {
            AdapterOutput.warn("What " + executable + " started may still run: " + ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
