package org.fuin.porelo.gate;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.fuin.porelo.core.process.BoundedPrograms;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.wire.BoundedCommand;

/**
 * Runs {@code git} for one smart-HTTP request, in bytes.
 *
 * <p>Deliberately not routed through {@code CommandRunner}: that seam works in strings, and the
 * pack protocol is binary. Decoding a pack as text and re-encoding it corrupts it - the symptom is
 * {@code inflate: data stream error} from the receiving end, which says nothing about the cause.
 * Anything carrying pack data has to stay in bytes from end to end.
 */
public class GitSubprocess implements GitHttpServer.GitProcess {

    /** How long one git request may take. */
    static final java.time.Duration TIMEOUT = java.time.Duration.ofMinutes(5);

    /** The most bytes kept of what a failed git said. */
    private static final int MOST_SAID = 4096;

    /** The program and what stands before git's arguments. */
    private final List<String> program;

    private final long timeoutSeconds;

    /** Whether git runs without the account's and the system's configuration. */
    private final boolean withoutConfig;

    /** Constructor using the {@code git} on the path and a five-minute timeout. */
    public GitSubprocess() {
        this(org.fuin.porelo.wire.LimitFactors.DEFAULT);
    }

    /**
     * Constructor using the {@code git} on the path and {@link #TIMEOUT} under the account's
     * factors.
     *
     * @param limits The factors.
     */
    public GitSubprocess(final org.fuin.porelo.wire.LimitFactors limits) {
        this(List.of("git"), timeout(limits), false);
    }

    /**
     * Returns how long one git request may take, in whole seconds, rounded up.
     *
     * @param limits The factors.
     * @return {@link #TIMEOUT} under {@code machines}.
     */
    static long timeout(final org.fuin.porelo.wire.LimitFactors limits) {
        return (limits.machines(TIMEOUT).toMillis() + 999) / 1000;
    }

    /**
     * Constructor.
     *
     * @param executable Program name or path.
     * @param timeoutSeconds How long a single request may take.
     */
    public GitSubprocess(String executable, long timeoutSeconds) {
        this(List.of(executable), timeoutSeconds, false);
    }

    private GitSubprocess(List<String> program, long timeoutSeconds, boolean withoutConfig) {
        this.program = List.copyOf(program);
        this.timeoutSeconds = timeoutSeconds;
        this.withoutConfig = withoutConfig;
    }

    /**
     * Returns a runner of the {@code git} on the path that reads neither the account's nor the
     * system's configuration, for a judgement no setting of the host may change.
     *
     * @return The runner, with a five-minute timeout.
     */
    public static GitSubprocess withoutConfig() {
        return withoutConfig(org.fuin.porelo.wire.LimitFactors.DEFAULT);
    }

    /**
     * Returns a runner as {@link #withoutConfig()} does, with {@link #TIMEOUT} under the account's
     * factors.
     *
     * @param limits The factors.
     * @return The runner.
     */
    public static GitSubprocess withoutConfig(final org.fuin.porelo.wire.LimitFactors limits) {
        return new GitSubprocess(List.of("git"), timeout(limits), true);
    }

    /**
     * Returns a runner as {@link #withoutConfig(org.fuin.porelo.wire.LimitFactors)} does, of a git
     * started by the given words and ended after the given time.
     *
     * @param program The words, git and its own options among them.
     * @param limit How long one request may take.
     * @return The runner.
     */
    static GitSubprocess withoutConfig(final List<String> program, final java.time.Duration limit) {
        return new GitSubprocess(program, Math.ceilDiv(limit.toMillis(), 1000), true);
    }

    /** The words that start git, a limit it is held to among them. */
    List<String> program() {
        return program;
    }

    private ProcessBuilder configured(final ProcessBuilder builder) {
        if (withoutConfig) {
            builder.environment().put("GIT_CONFIG_GLOBAL", "/dev/null");
            builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
            // What it says of an error is read in English.
            builder.environment().put("LC_ALL", "C");
        }
        return builder;
    }

    @Override
    public void stream(List<String> arguments, java.nio.file.Path input, OutputStream output)
            throws IOException {

        final List<String> command = new ArrayList<>(program);
        command.addAll(arguments);

        // Read from the file and written as it comes: a push or a fetch is held by neither side in
        // memory whole.
        transfer(
                arguments,
                configured(new ProcessBuilder(BoundedPrograms.held(command)))
                        .redirectInput(input.toFile()),
                output,
                false,
                false);
    }

    @Override
    public boolean streamKilled(
            List<String> arguments, java.nio.file.Path input, OutputStream output)
            throws IOException {
        final List<String> command = new ArrayList<>(program);
        command.addAll(arguments);
        return transfer(
                arguments,
                configured(new ProcessBuilder(BoundedPrograms.held(command)))
                        .redirectInput(input.toFile()),
                output,
                false,
                true);
    }

    /**
     * Runs git without input and hands its output to {@code output} as it comes, so the caller
     * keeps only what it needs; a git that exits other than 0 fails, as {@link #runOrFail} does.
     *
     * @param arguments The arguments after the program.
     * @param output Takes the output; an exception it throws ends git.
     * @throws IOException When git cannot be run, takes too long, exits other than 0, or the output
     *     cannot be taken.
     */
    public void streamOrFail(List<String> arguments, OutputStream output) throws IOException {
        final List<String> command = new ArrayList<>(program);
        command.addAll(arguments);
        transfer(
                arguments,
                configured(new ProcessBuilder(BoundedPrograms.held(command))),
                output,
                true,
                false);
    }

    /** A git that exited other than 0, with what ended it. */
    static final class Failed extends IOException {

        private static final long serialVersionUID = 1L;

        private final boolean timedOut;

        private final String said;

        private final int code;

        Failed(final String message, final boolean timedOut, final String said, final int code) {
            super(message);
            this.timedOut = timedOut;
            this.said = said;
            this.code = code;
        }

        /** Whether it, or a program it started, was killed by somebody other than its limit. */
        boolean killed() {
            return !timedOut && (code == KILLED || saysKilled(said));
        }

        /** Whether it was ended at its limit of time. */
        boolean timedOut() {
            return timedOut;
        }

        /** The start of what it said as its error; it can hold the content's text. */
        String said() {
            return said;
        }
    }

    /** The exit code of a program that signal 9 ended. */
    static final int KILLED = 137;

    /** How long git's last words are waited for once it has ended. */
    private static final long LAST_WORDS_SECONDS = 5;

    /** Whether git says that a program it started was killed; it never translates that line. */
    static boolean saysKilled(final String said) {
        return said.lines()
                .anyMatch(
                        line ->
                                line.startsWith("error: ")
                                        && line.stripTrailing().endsWith(" died of signal 9"));
    }

    /**
     * Says whether something failed because a git was killed.
     *
     * @param failure What was thrown.
     * @return Whether it, or what caused it, is a git that signal 9 ended, itself or a program it
     *     started.
     */
    static boolean killed(final Throwable failure) {
        for (Throwable each = failure; each != null; each = each.getCause()) {
            if (each instanceof Failed git && git.killed()) {
                return true;
            }
            if (each instanceof CommandException command) {
                final CommandResult result = command.getResult();
                if (result != null
                        && (result.exitCode() == KILLED || saysKilled(command.standardError()))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Reads the start of what git says as its error, and the rest without keeping it. */
    private static String words(final Process process) throws IOException {
        try (java.io.InputStream error = process.getErrorStream()) {
            final byte[] start = error.readNBytes(MOST_SAID);
            error.transferTo(OutputStream.nullOutputStream());
            return new String(start, java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private boolean transfer(
            List<String> arguments,
            ProcessBuilder builder,
            OutputStream output,
            boolean mustSucceed,
            boolean heard)
            throws IOException {
        final Process process = builder.start();
        final FutureTask<String> said = new FutureTask<>(() -> words(process));
        Thread.ofVirtual().start(said);
        final AtomicBoolean timedOut = new AtomicBoolean();
        // The limit runs from the start, on a thread of its own: a git that hangs is ended, and the
        // copy below with it.
        final Thread watch =
                Thread.ofVirtual()
                        .start(
                                () -> {
                                    try {
                                        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                                            timedOut.set(true);
                                            process.destroyForcibly();
                                        }
                                    } catch (InterruptedException ex) {
                                        process.destroyForcibly();
                                    }
                                });
        try (java.io.InputStream in = process.getInputStream()) {
            if (builder.redirectInput().equals(ProcessBuilder.Redirect.PIPE)) {
                // Given no input, git reads an end at once.
                process.getOutputStream().close();
            }
            try {
                in.transferTo(output);
            } catch (IOException ex) {
                if (mustSucceed && timedOut.get()) {
                    // Ending git closed what it was read from.
                    throw new Failed(
                            "git " + arguments.getFirst() + " timed out", true, "", KILLED);
                }
                throw ex;
            }
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                throw new IOException(
                        "git "
                                + arguments.getFirst()
                                + " timed out after "
                                + timeoutSeconds
                                + " s");
            }
            if (process.exitValue() != 0) {
                final String error =
                        timedOut.get() ? "" : said.get(timeoutSeconds, TimeUnit.SECONDS);
                refuseOutOfMemory(arguments, builder, error, process.exitValue());
                if (mustSucceed) {
                    throw new Failed(
                            "git " + arguments.getFirst() + " exited " + process.exitValue(),
                            timedOut.get(),
                            error,
                            process.exitValue());
                }
            }
            return heard
                    && !timedOut.get()
                    && (process.exitValue() == KILLED
                            || saysKilled(said.get(LAST_WORDS_SECONDS, TimeUnit.SECONDS)));
        } catch (ExecutionException | TimeoutException ex) {
            throw new IOException("what git said could not be read", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while running git", ex);
        } finally {
            process.destroyForcibly();
            watch.interrupt();
        }
    }

    /** A git that met its bound is told as that, also where a git that fails is an answer. */
    private static void refuseOutOfMemory(
            final List<String> arguments,
            final ProcessBuilder builder,
            final String error,
            final int code)
            throws Failed {
        if (BoundedPrograms.exhaustedAtEitherEnd(error)) {
            throw new Failed(
                    "git "
                            + arguments.getFirst()
                            + " "
                            + BoundedCommand.reached(BoundedCommand.boundIn(builder.command())),
                    false,
                    error,
                    code);
        }
    }

    @Override
    public byte[] run(List<String> arguments, byte[] input) throws IOException {
        return running(arguments, input, false);
    }

    @Override
    public byte[] runOrFail(List<String> arguments, byte[] input) throws IOException {
        return running(arguments, input, true);
    }

    private byte[] running(List<String> arguments, byte[] input, boolean mustSucceed)
            throws IOException {

        final List<String> command = new ArrayList<>(program);
        command.addAll(arguments);

        final ProcessBuilder builder =
                configured(new ProcessBuilder(BoundedPrograms.held(command)));
        final Process process = builder.start();
        final FutureTask<String> error = new FutureTask<>(() -> words(process));
        Thread.ofVirtual().start(error);

        // Written on a separate thread: receive-pack answers while it is still reading, so writing
        // the whole request first can fill both pipe buffers and deadlock.
        final Thread writer =
                Thread.ofVirtual()
                        .start(
                                () -> {
                                    try (OutputStream out = process.getOutputStream()) {
                                        out.write(input);
                                    } catch (IOException ex) {
                                        // git closed its input early, which it is entitled to do.
                                    }
                                });

        // Read on a thread of its own, so the limit runs from the start: read here first, it began
        // only once git had closed its output, and a git that hung held its request for ever.
        final java.util.concurrent.CompletableFuture<byte[]> output =
                new java.util.concurrent.CompletableFuture<>();
        Thread.ofVirtual()
                .start(
                        () -> {
                            try {
                                output.complete(process.getInputStream().readAllBytes());
                            } catch (IOException ex) {
                                output.completeExceptionally(ex);
                            }
                        });
        try {
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                throw new IOException(
                        "git "
                                + arguments.getFirst()
                                + " timed out after "
                                + timeoutSeconds
                                + " s");
            }
            writer.join();
            final byte[] said = output.get(timeoutSeconds, TimeUnit.SECONDS);
            if (process.exitValue() != 0) {
                refuseOutOfMemory(
                        arguments,
                        builder,
                        error.get(timeoutSeconds, TimeUnit.SECONDS),
                        process.exitValue());
            }
            if (mustSucceed && process.exitValue() != 0) {
                throw new Failed(
                        "git " + arguments.getFirst() + " exited " + process.exitValue(),
                        false,
                        "",
                        process.exitValue());
            }
            return said;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while running git", ex);
        } catch (java.util.concurrent.ExecutionException ex) {
            throw new IOException(
                    "git " + arguments.getFirst() + " could not be read: " + ex.getCause(), ex);
        } catch (java.util.concurrent.TimeoutException ex) {
            throw new IOException(
                    "git " + arguments.getFirst() + " timed out after " + timeoutSeconds + " s",
                    ex);
        } finally {
            // Whatever ended the request, git does not outlive it.
            process.destroyForcibly();
        }
    }
}
