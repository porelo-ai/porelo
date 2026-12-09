package org.fuin.porelo.build.api;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
 * <p>Shared by the build and the review client, so both start, bound and end an adapter alike. One
 * caller at a time: a question and its answer share one connection.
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

    /** What ends a line of an adapter's output that was cut at {@link #LINE_LIMIT} characters. */
    static final String CUT = " [cut]";

    /** The most characters of one line of an adapter's output that reach the caller's log. */
    static final int LINE_LIMIT = 1_000;

    private static final System.Logger LOG = System.getLogger(AdapterProcess.class.getName());

    private final Path executable;

    private final Path socket;

    private final LimitFactors limits;

    private final Duration readyLimit;

    private final Duration callLimit;

    private final Duration endWait;

    private final Handshake handshake;

    private Running running;

    /** Set when an answer broke off or could not be read: the connection holds no next answer. */
    private boolean dead;

    /** The adapter's process and the connection to it. */
    private record Running(Process process, VarlinkClient client) {}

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
        this.running = start();
    }

    /**
     * Returns how long one question may take.
     *
     * @return The limit.
     */
    Duration callLimit() {
        return callLimit;
    }

    /**
     * Asks one question, starting the adapter again first when its process has ended or its last
     * answer broke off.
     *
     * @param method The fully qualified method.
     * @param parameters Its parameters.
     * @return The answer.
     * @throws BuildReaderException When the adapter had to be started again and would not start:
     *     the question was never sent.
     * @throws VarlinkTimeoutException When it did not answer in time; its process is ended.
     * @throws VarlinkException When the call failed: with an error name as the adapter answered,
     *     without one when the connection failed or the answer could not be read, its process then
     *     ended.
     */
    Map<String, Object> call(final String method, final Map<String, Object> parameters) {
        return ask(method, client -> client.call(method, parameters, callLimit));
    }

    /**
     * Asks one question with {@code more}, as {@link #call} asks, and collects its replies.
     *
     * @param method The fully qualified method.
     * @param parameters Its parameters.
     * @param eachReply How long each reply may take, the first counted from sending the call.
     * @return Every reply's parameters in order, the last the one that said no more follow.
     * @throws BuildReaderException As {@link #call}.
     * @throws VarlinkTimeoutException When a reply did not come in time; its process is ended.
     * @throws VarlinkException As {@link #call}.
     */
    List<Map<String, Object>> callMore(
            final String method, final Map<String, Object> parameters, final Duration eachReply) {
        return ask(
                method,
                client -> {
                    final List<Map<String, Object>> replies = new ArrayList<>();
                    client.callMore(method, parameters, replies::add, eachReply);
                    return replies;
                });
    }

    /** Puts one question to the adapter, ending it when the connection holds no next answer. */
    private <T> T ask(final String method, final Function<VarlinkClient, T> question) {
        if (dead || !running.process().isAlive()) {
            // Killed for not answering in time, gone by itself, or left mid-answer: one that cannot
            // answer now must not leave every later question unanswered or read a stale answer.
            closeQuietly(running.client());
            ended(running.process());
            running = start();
            dead = false;
        }
        final Running asked = running;
        try {
            return question.apply(asked.client());
        } catch (VarlinkTimeoutException ex) {
            // Killed, so the next question starts it again rather than reading this answer late.
            broken(asked);
            throw ex;
        } catch (VarlinkException ex) {
            if (ex.getErrorName() == null) {
                // The connection failed, not the question: the reader is gone or going. It is
                // ended here, so the next question starts it again rather than asking it.
                broken(asked);
            }
            throw ex;
        } catch (RuntimeException ex) {
            // A frame that is no varlink answer, or a call cut short: what is left unread on the
            // connection could be taken as the next question's answer.
            broken(asked);
            throw new VarlinkException("the answer of " + method + " could not be read", ex);
        }
    }

    /** Marks the adapter dead and ends its process, so the next question starts it again. */
    private void broken(final Running asked) {
        dead = true;
        ended(asked.process());
    }

    @Override
    public void close() {
        final Process process = running.process();
        closeQuietly(running.client());
        process.destroy();
        try {
            if (!process.waitFor(endWait.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
        try {
            Files.deleteIfExists(socket);
        } catch (IOException ex) {
            // The socket is this adapter's alone, in a directory that goes with the task.
        }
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
    private Running start() {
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
            return new Running(process, opened);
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
                                        drain(reader);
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

    /**
     * Keeps reading what the adapter writes after it is ready, so a line more never meets a full
     * pipe, and logs each line under the adapter's file name: its standard error is merged in, and
     * it is where an adapter says what it measured.
     */
    private void drain(final BufferedReader reader) {
        final String name = String.valueOf(executable.getFileName());
        Thread.ofPlatform()
                .daemon()
                .name("porelo-build-reader-output")
                .start(
                        () -> {
                            try (reader) {
                                String line;
                                while ((line = boundedLine(reader)) != null) {
                                    if (!line.isEmpty()) {
                                        LOG.log(System.Logger.Level.INFO, name + ": " + line);
                                    }
                                }
                            } catch (IOException ex) {
                                // The adapter ended.
                            }
                        });
    }

    /**
     * Reads one line, keeping at most {@link #LINE_LIMIT} characters of it, each control character
     * as a space, so one line of the adapter stays one bounded line of the log.
     *
     * @param reader The adapter's output.
     * @return The line, stripped and ending in {@link #CUT} when it was longer; {@code null} at the
     *     end of the output.
     * @throws IOException When the output cannot be read.
     */
    static @Nullable String boundedLine(final Reader reader) throws IOException {
        final StringBuilder kept = new StringBuilder();
        boolean cut = false;
        boolean any = false;
        int read;
        while ((read = reader.read()) != -1 && read != '\n') {
            any = true;
            if (kept.length() < LINE_LIMIT) {
                kept.append(Character.isISOControl(read) ? ' ' : (char) read);
            } else {
                cut = true;
            }
        }
        if (read == -1 && !any) {
            return null;
        }
        final String line = kept.toString().strip();
        return cut ? line + CUT : line;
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
