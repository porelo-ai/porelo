package org.fuin.porelo.wire.adapter;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.wire.BoundedCommand;
import org.fuin.porelo.wire.HostSystem;
import org.fuin.porelo.wire.ProcessGroup;
import org.jspecify.annotations.Nullable;

/**
 * An adapter's {@code describe} run with its output read through a named pipe of its own, so that
 * the end of the output is seen only when the adapter and every process it left holding its output
 * have closed it.
 *
 * <p>A pipe the JDK makes for a process is drained and closed when the process ends, so a child
 * that writes after its parent ended is missed. The named pipe lies in a directory only this user
 * can enter; it is opened for reading on a thread of its own before the process starts, and never
 * for reading and writing, so its end is the end of every writer.
 *
 * <p>Windows has no such pipe, so the output is read there through the one the JDK makes: what a
 * child writes after the adapter ended is missed, and the adapter is refused.
 *
 * <p>{@link #close()} ends what the run left, the process's session included unless {@link
 * #succeeded()} was said, frees the reader and removes the pipe and its directory.
 */
public final class DescribeOutput implements AutoCloseable {

    /** The prefix of the reader thread's name. */
    static final String THREAD = "describe-output-";

    private static final AtomicLong NUMBER = new AtomicLong();

    private static final String MKFIFO = "mkfifo";

    /** Where the named pipe lies; {@code null} when the JDK's own is read. */
    private final @Nullable Path directory;

    private final @Nullable Path fifo;

    private final Thread reader;

    private final AtomicReference<@Nullable FileChannel> channel = new AtomicReference<>();

    private final CompletableFuture<byte[]> reading = new CompletableFuture<>();

    private final Set<ProcessHandle> started = new LinkedHashSet<>();

    private @Nullable Process process;

    private boolean succeeded;

    private DescribeOutput(final @Nullable Path directory, final int mostBytes) {
        this.directory = directory;
        this.fifo = directory == null ? null : directory.resolve("output");
        this.reader =
                Thread.ofPlatform()
                        .daemon()
                        .name(THREAD + NUMBER.incrementAndGet())
                        .unstarted(() -> read(mostBytes + 1));
    }

    /**
     * Starts a process with its output going to a named pipe of its own.
     *
     * @param builder The process, its command, environment, input and error already set; its output
     *     is set here.
     * @param mostBytes The most bytes of output that are wanted; one more is read, so that more is
     *     seen.
     * @return The running process with its output being read.
     * @throws IOException When the process does not start; nothing is left behind.
     * @throws IllegalStateException When the named pipe cannot be made, {@code mkfifo} missing
     *     among the causes.
     */
    public static DescribeOutput start(final ProcessBuilder builder, final int mostBytes)
            throws IOException {
        return HostSystem.current() == HostSystem.WINDOWS
                ? startPlain(builder, mostBytes)
                : start(builder, mostBytes, Path.of(System.getProperty("java.io.tmpdir")), MKFIFO);
    }

    /** Starts a process with its output read through the pipe the JDK makes. */
    static DescribeOutput startPlain(final ProcessBuilder builder, final int mostBytes)
            throws IOException {
        final DescribeOutput output = new DescribeOutput(null, mostBytes);
        output.process =
                BoundedCommand.held(
                        BoundedCommand.ADAPTER,
                        builder.redirectOutput(ProcessBuilder.Redirect.PIPE).start());
        output.reader.start();
        return output;
    }

    /**
     * Starts as {@link #start(ProcessBuilder, int)}, the pipe under a parent and made by a tool.
     */
    static DescribeOutput start(
            final ProcessBuilder builder,
            final int mostBytes,
            final Path parent,
            final String mkfifo)
            throws IOException {
        final Path directory;
        try {
            directory =
                    Files.createTempDirectory(
                            parent,
                            "describe-",
                            PosixFilePermissions.asFileAttribute(
                                    PosixFilePermissions.fromString("rwx------")));
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "No directory for a describe's output could be made under "
                            + parent
                            + ": "
                            + ex.getMessage(),
                    ex);
        }
        final DescribeOutput output = new DescribeOutput(directory, mostBytes);
        try {
            final Path fifo = output.pipe();
            output.makeFifo(mkfifo, fifo);
            output.reader.start();
            output.process =
                    BoundedCommand.held(
                            BoundedCommand.ADAPTER,
                            builder.redirectOutput(ProcessBuilder.Redirect.to(fifo.toFile()))
                                    .start());
            return output;
        } catch (IOException | RuntimeException ex) {
            output.close();
            throw ex;
        }
    }

    /** Runs a program as the leader of a group of its own, as {@link ProcessGroup} does it. */
    public static List<String> inOwnSession(final String... command) {
        return ProcessGroup.leading(List.of(command));
    }

    /**
     * Waits for the output's end.
     *
     * @param deadline The {@link System#nanoTime()} by which it must have ended.
     * @return What was written, at most one byte more than the bound; empty when the deadline
     *     passed first.
     * @throws IOException When the output could not be read.
     * @throws InterruptedException When the wait was interrupted.
     */
    public Optional<byte[]> read(final long deadline) throws IOException, InterruptedException {
        final Process running = running();
        while (true) {
            running.descendants().forEach(started::add);
            final long left = deadline - System.nanoTime();
            if (left <= 0) {
                return Optional.empty();
            }
            try {
                return Optional.of(
                        reading.get(
                                Math.min(left, TimeUnit.MILLISECONDS.toNanos(50)),
                                TimeUnit.NANOSECONDS));
            } catch (TimeoutException ex) {
                // Looked at again.
            } catch (ExecutionException ex) {
                final Throwable cause = ex.getCause();
                throw cause instanceof IOException io
                        ? io
                        : new IOException(String.valueOf(cause), cause);
            }
        }
    }

    /**
     * Waits for the process to end.
     *
     * @param deadline The {@link System#nanoTime()} by which it must have ended.
     * @return Whether it ended in time.
     * @throws InterruptedException When the wait was interrupted.
     */
    public boolean ended(final long deadline) throws InterruptedException {
        return running().waitFor(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
    }

    /**
     * The ended process's exit value.
     *
     * @return The exit value.
     */
    public int exitValue() {
        return running().exitValue();
    }

    /** Says the run ended well, so its session is not ended as a whole on {@link #close()}. */
    public void succeeded() {
        succeeded = true;
    }

    /**
     * Ends the process and what it started, the session too unless it {@link #succeeded()}, frees
     * the reader and removes the named pipe and its directory.
     */
    @Override
    public void close() {
        final Process running = process;
        if (running != null) {
            running.descendants().forEach(started::add);
            started.forEach(ProcessHandle::destroyForcibly);
            running.destroyForcibly();
            // macOS says of no process that its parent ended who had started it.
            if (fifo != null && (!succeeded || HostSystem.current() == HostSystem.MACOS)) {
                ProcessGroup.end(running.pid());
            }
        }
        final FileChannel open = channel.get();
        if (open != null) {
            try {
                open.close();
            } catch (IOException ex) {
                // Closed to free the reader; it ends either way.
            }
        }
        // An interrupt does not cut the release short: a reader left in open would never end.
        boolean interrupted = false;
        for (int tries = 0; reader.isAlive() && tries < 100; tries++) {
            release();
            try {
                reader.join(50);
            } catch (InterruptedException ex) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        if (fifo == null || directory == null) {
            return;
        }
        try {
            Files.deleteIfExists(fifo);
            Files.deleteIfExists(directory);
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "The output directory " + directory + " could not be removed", ex);
        }
    }

    private Process running() {
        final Process running = process;
        if (running == null) {
            throw new IllegalStateException("The describe did not start");
        }
        return running;
    }

    private Path pipe() {
        return Objects.requireNonNull(fifo, "the named pipe of this output");
    }

    private void makeFifo(final String mkfifo, final Path fifo) {
        final Process making;
        try {
            making =
                    new ProcessBuilder(mkfifo, "-m", "600", fifo.toString())
                            .redirectErrorStream(true)
                            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                            .redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")))
                            .start();
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "The named pipe for a describe's output cannot be made: "
                            + mkfifo
                            + " does not run: "
                            + ex.getMessage(),
                    ex);
        }
        try {
            if (!making.waitFor(10, TimeUnit.SECONDS)) {
                making.destroyForcibly();
                throw new IllegalStateException(
                        "The named pipe for a describe's output cannot be made: "
                                + mkfifo
                                + " did not end");
            }
        } catch (InterruptedException ex) {
            making.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IllegalStateException(
                    "The named pipe for a describe's output was not waited for", ex);
        }
        if (making.exitValue() != 0) {
            throw new IllegalStateException(
                    "The named pipe for a describe's output cannot be made: "
                            + mkfifo
                            + " ended with "
                            + making.exitValue());
        }
    }

    /**
     * The reader: opens the pipe for reading only and reads it to its end or one past the bound.
     */
    private void read(final int bytes) {
        if (fifo == null) {
            try {
                reading.complete(running().getInputStream().readNBytes(bytes));
            } catch (IOException | RuntimeException ex) {
                reading.completeExceptionally(ex);
            }
            return;
        }
        try (FileChannel open =
                FileChannel.open(pipe(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            channel.set(open);
            final InputStream in = Channels.newInputStream(open);
            reading.complete(in.readNBytes(bytes));
        } catch (IOException | RuntimeException ex) {
            reading.completeExceptionally(ex);
        }
    }

    /**
     * Frees a reader still waiting in its open: an open for reading and writing from this side
     * counts as a writer and never waits itself; once closed again, the reader sees the end.
     */
    private void release() {
        if (fifo == null
                || channel.get() != null
                || !Files.exists(fifo, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (FileChannel ignored =
                FileChannel.open(
                        fifo,
                        StandardOpenOption.READ,
                        StandardOpenOption.WRITE,
                        LinkOption.NOFOLLOW_LINKS)) {
            // Opened and closed: a waiting reader sees its end.
        } catch (IOException ex) {
            // The pipe is gone or the reader is past its open; the next look tells.
        }
    }
}
