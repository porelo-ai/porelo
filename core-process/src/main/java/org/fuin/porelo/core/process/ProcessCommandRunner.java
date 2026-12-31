package org.fuin.porelo.core.process;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.wire.HostSystem;

/**
 * Runs external programs with {@link ProcessBuilder}.
 *
 * <p>Output is drained on virtual threads. A program that fills a pipe buffer while nobody reads it
 * blocks forever, and {@code podman build} on a large base image fills one easily.
 */
public class ProcessCommandRunner implements CommandRunner {

    private final Duration timeout;

    /** Constructor with a default timeout of ten minutes. */
    public ProcessCommandRunner() {
        this(Duration.ofMinutes(10));
    }

    /**
     * Constructor with a timeout.
     *
     * @param timeout How long a program may run before it is killed.
     */
    public ProcessCommandRunner(Duration timeout) {
        this.timeout = timeout;
    }

    @Override
    public CommandResult run(Command command) {
        return running(command, null, null, null);
    }

    @Override
    public CommandResult run(
            final Command command, final java.util.function.Consumer<String> lines) {
        return running(command, Handing.to(lines), null, null);
    }

    @Override
    public CommandResult streamOutput(
            final Command command, final java.util.function.Consumer<String> lines) {
        return running(command, null, null, lines);
    }

    @Override
    public CommandResult followOutput(
            final Command command,
            final java.util.function.Predicate<String> wanted,
            final java.util.function.Consumer<String> lines) {
        return running(command, null, Handing.of(wanted, lines), null);
    }

    @Override
    public OpenProgram open(final Command command) {
        if (command.input() != null || command.binaryInput() != null) {
            throw new IllegalArgumentException("a program kept open is asked, not given an input");
        }
        final ProgramSpan span = ProgramSpan.of(command.arguments());
        boolean opened = false;
        try {
            final OpenProgram program =
                    new StartedProgram(
                            command,
                            start(builder(command, span)),
                            limit(command),
                            span,
                            this::judged);
            opened = true;
            return program;
        } catch (final IOException ex) {
            throw new CommandException(command, ex);
        } finally {
            if (!opened) {
                span.failed("NotRun");
                span.close();
            }
        }
    }

    /** Refuses a result that shows the program met a bound of the runner's; none here. */
    CommandResult judged(final CommandResult result) {
        return result;
    }

    private CommandResult running(
            final Command command,
            final @org.jspecify.annotations.Nullable Handing errors,
            final @org.jspecify.annotations.Nullable Handing followed,
            final java.util.function.@org.jspecify.annotations.Nullable Consumer<String> output) {
        try (ProgramSpan span = ProgramSpan.of(command.arguments())) {
            try {
                final CommandResult result = running(command, errors, followed, output, span);
                span.ended(result.exitCode());
                return result;
            } catch (final CommandException ex) {
                span.failed(ex.timedOut() ? "TimedOut" : ex.cancelled() ? "Cancelled" : "NotRun");
                throw ex;
            } catch (final RuntimeException ex) {
                span.failed("OutputRefused");
                throw ex;
            }
        }
    }

    private CommandResult running(
            final Command command,
            final @org.jspecify.annotations.Nullable Handing errors,
            final @org.jspecify.annotations.Nullable Handing followed,
            final java.util.function.@org.jspecify.annotations.Nullable Consumer<String> output,
            final ProgramSpan span) {

        final ProcessBuilder builder = builder(command, span);

        try {

            // A streamed output is read from a FIFO the runner owns: the JDK's own pipe is replaced
            // by an empty stream when the program exits between two reads of it, which ended an
            // output a grandchild still held.
            final Fifo fifo = output == null || !Fifo.NAMED ? null : Fifo.create(builder);
            final Process process;
            try {
                process = start(builder);
            } catch (final Throwable ex) {
                // Whatever ends the start, an Error too, leaves nothing open or on disk.
                if (fifo != null) {
                    fifo.abort();
                }
                throw ex;
            }
            if (fifo != null) {
                fifo.started();
            }

            final Streamed streamed =
                    output == null ? null : new Streamed(output, () -> end(process));
            final Drain out =
                    new Drain(
                            fifo == null ? process.getInputStream() : fifo.reader(),
                            followed,
                            streamed);
            final Handing handing = errors != null ? errors : followed;
            if (handing != null) {
                handing.begin();
            }
            final Drain err = new Drain(process.getErrorStream(), errors, null);
            // Java makes up for a virtual thread that reads a program's own pipe, not for one that
            // reads this one: a few such reads at once kept every other output from being read.
            final Thread outThread =
                    (fifo == null ? Thread.ofVirtual() : Thread.ofPlatform().daemon()).start(out);
            final Thread errThread = Thread.ofVirtual().start(err);

            // Written on a thread of its own, so the limit runs from the start: written first, a
            // child that did not read it blocked the caller unbounded, and one that exited without
            // reading it failed a command that had succeeded.
            final Thread inputThread = Thread.ofVirtual().start(() -> writeInput(process, command));

            final Duration limit = limit(command);
            try {
                if (!process.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS)) {
                    endAndWait(process);
                    finish(outThread, errThread, fifo);
                    throw CommandException.timedOut(command, limit, err.text());
                }
                finish(outThread, errThread, fifo);
                if (streamed != null) {
                    return streamedResult(command, process, streamed, err.text());
                }
                return new CommandResult(
                        command, process.exitValue(), out.text(), err.text(), out.cut());
            } catch (InterruptedException ex) {
                // Called off: the program and everything it started end now, and the caller hears
                // a cancellation, not a failure of the program's own.
                endAndWait(process);
                Thread.currentThread().interrupt();
                throw CommandException.cancelled(command, err.text());
            } finally {
                joinInput(inputThread);
                if (handing != null) {
                    handing.end();
                }
                if (streamed != null) {
                    streamed.close();
                }
                if (fifo != null) {
                    fifo.remove();
                }
            }

        } catch (IOException ex) {
            throw new CommandException(command, ex);
        }
    }

    /** The arguments as Java has to be given them for the program to read each as it stands. */
    private static java.util.List<String> given(final Command command) {
        return org.fuin.porelo.wire.HostSystem.current() == org.fuin.porelo.wire.HostSystem.WINDOWS
                ? command.arguments().stream().map(ProcessCommandRunner::quoteKept).toList()
                : command.arguments();
    }

    /**
     * An argument whose quotes a program of Windows still finds in it: Java puts quotes round one
     * with a blank and leaves its own as they are, so that they end it early.
     */
    static String quoteKept(final String argument) {
        return argument.replaceAll("(\\\\*)\"", "$1$1\\\\\"");
    }

    private static ProcessBuilder builder(final Command command, final ProgramSpan span) {
        final ProcessBuilder builder = new ProcessBuilder(given(command));
        if (command.workingDirectory() != null) {
            builder.directory(command.workingDirectory().toFile());
        }
        if (!command.inheritsEnvironment()) {
            // A chosen environment: nothing of the caller's reaches it but what the command names.
            builder.environment().clear();
        }
        builder.environment().putAll(command.environment());
        if (command.environment().containsKey(ProgramSpan.SERVICE)) {
            span.handTo(builder.environment());
        }
        return builder;
    }

    /** The shorter of the runner's limit and the command's own, unless it stands in its place. */
    private Duration limit(final Command command) {
        final Duration own = command.timeout();
        return own != null && (command.limitInstead() || own.compareTo(timeout) < 0)
                ? own
                : timeout;
    }

    /**
     * What a run whose standard output was handed over left behind, once every line of it was: one
     * still held open by a grandchild, cut short by a line too long, or ended by its consumer is
     * not.
     */
    private static CommandResult streamedResult(
            final Command command,
            final Process process,
            final Streamed streamed,
            final String standardError) {
        if (!streamed.close()) {
            throw new CommandException(
                    command,
                    new IOException("its standard output did not end with it"),
                    standardError);
        }
        final Exception failure = streamed.failure();
        if (failure instanceof RuntimeException consumer) {
            throw consumer;
        }
        if (failure != null) {
            throw new CommandException(command, failure, standardError);
        }
        return new CommandResult(command, process.exitValue(), "", standardError);
    }

    /**
     * A named pipe in a private directory that a program's standard output is redirected to, so no
     * stream of the JDK stands between the program and the reader: it ends only when the last
     * writer, the program or any grandchild, has closed it. Java cannot make a named pipe by
     * itself, so libc's {@code mkfifo} does, called through the foreign function interface.
     *
     * <p>Opening a named pipe blocks until the other end is open, so the runner holds both ends
     * itself while the program starts: it opens it for reading and writing, which does not block,
     * then for reading alone, and lets go of the writing end once the program holds its own. The
     * names are removed when the run ends; what is open stays open.
     */
    private static final class Fifo {

        /**
         * Whether the system has named pipes among its files. Windows has none, and the JDK reads a
         * program's own pipe to its end there.
         */
        private static final boolean NAMED = HostSystem.current() != HostSystem.WINDOWS;

        private final java.nio.file.Path directory;

        private final java.nio.file.Path path;

        private final java.io.RandomAccessFile hold;

        private final java.io.FileInputStream reader;

        private Fifo(
                final java.nio.file.Path directory,
                final java.nio.file.Path path,
                final java.io.RandomAccessFile hold,
                final java.io.FileInputStream reader) {
            this.directory = directory;
            this.path = path;
            this.hold = hold;
            this.reader = reader;
        }

        /** Makes the pipe, and has the builder send its program's standard output to it. */
        private static Fifo create(final ProcessBuilder builder) throws IOException {
            final java.nio.file.Path directory =
                    java.nio.file.Files.createTempDirectory(
                            "porelo-output",
                            java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                                    java.nio.file.attribute.PosixFilePermissions.fromString(
                                            "rwx------")));
            final java.nio.file.Path path = directory.resolve("output");
            java.io.RandomAccessFile hold = null;
            java.io.FileInputStream reader = null;
            try {
                Mkfifo.make(path);
                hold = new java.io.RandomAccessFile(path.toFile(), "rw");
                reader = new java.io.FileInputStream(path.toFile());
                builder.redirectOutput(path.toFile());
                return new Fifo(directory, path, hold, reader);
            } catch (final Throwable ex) {
                closeQuietly(reader);
                closeQuietly(hold);
                remove(path, directory);
                throw ex;
            }
        }

        private InputStream reader() {
            return reader;
        }

        /** The program holds the writing end: ours is let go. */
        private void started() {
            closeQuietly(hold);
        }

        /**
         * Has the system say anew that the last writer is gone, which macOS now and then does not
         * tell a reader that waits: the writing end is opened and closed once more. It says nothing
         * while another program holds that end. Opened for reading too, it never blocks.
         */
        private void sayTheEndAgain() {
            try {
                new java.io.RandomAccessFile(path.toFile(), "rw").close();
            } catch (IOException ex) {
                // The reader waits on, and its output is refused as unended.
            }
        }

        private void remove() {
            remove(path, directory);
        }

        /** The program did not start: nothing is left open or on disk. */
        private void abort() {
            closeQuietly(reader);
            started();
            remove();
        }

        private static void closeQuietly(
                final java.io.@org.jspecify.annotations.Nullable Closeable closeable) {
            if (closeable != null) {
                try {
                    closeable.close();
                } catch (IOException ex) {
                    // Nothing more to release.
                }
            }
        }

        private static void remove(
                final java.nio.file.Path path, final java.nio.file.Path directory) {
            try {
                java.nio.file.Files.deleteIfExists(path);
                java.nio.file.Files.deleteIfExists(directory);
            } catch (IOException ex) {
                // A temporary name left behind; the pipe itself is gone from every reader's view.
            }
        }
    }

    /** libc's {@code mkfifo}, owner-only. */
    private static final class Mkfifo {

        private static final int OWNER_ONLY = 0600;

        private static final java.lang.foreign.MemoryLayout STATE =
                java.lang.foreign.Linker.Option.captureStateLayout();

        private static final java.lang.invoke.VarHandle ERRNO =
                STATE.varHandle(java.lang.foreign.MemoryLayout.PathElement.groupElement("errno"));

        /** Resolved on first use, so a missing symbol fails the call it serves, not a class. */
        private static final class Handle {

            private static final java.lang.invoke.MethodHandle CALL = call();
        }

        private static java.lang.invoke.MethodHandle call() {
            final java.lang.foreign.Linker linker = java.lang.foreign.Linker.nativeLinker();
            return linker.downcallHandle(
                    linker.defaultLookup()
                            .find("mkfifo")
                            .orElseThrow(
                                    () ->
                                            new CommandException(
                                                    Command.of("mkfifo"),
                                                    new IllegalStateException(
                                                            "Symbol 'mkfifo' not found in libc"))),
                    java.lang.foreign.FunctionDescriptor.of(
                            java.lang.foreign.ValueLayout.JAVA_INT,
                            java.lang.foreign.ValueLayout.ADDRESS,
                            java.lang.foreign.ValueLayout.JAVA_INT),
                    java.lang.foreign.Linker.Option.captureCallState("errno"));
        }

        private static void make(final java.nio.file.Path path) {
            try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
                final java.lang.foreign.MemorySegment state = arena.allocate(STATE);
                final int result =
                        (int)
                                Handle.CALL.invokeExact(
                                        state, arena.allocateFrom(path.toString()), OWNER_ONLY);
                if (result != 0) {
                    throw new CommandException(
                            Command.of("mkfifo", path.toString()),
                            new IllegalStateException(
                                    "mkfifo failed, errno=" + (int) ERRNO.get(state, 0L)));
                }
            } catch (CommandException ex) {
                throw ex;
            } catch (Throwable ex) {
                throw new CommandException(Command.of("mkfifo", path.toString()), ex);
            }
        }
    }

    /** Starts the child; replaceable for tests of pipe shutdown ordering. */
    protected Process start(ProcessBuilder builder) throws IOException {
        return builder.start();
    }

    /**
     * How long the output is waited for once the program has ended: a grandchild may hold it open
     * for ever.
     */
    private static final long OUTPUT_GRACE_MILLIS = 2000;

    /** How long until an ended program that is still there is looked at again. */
    private static final long LOOKED_AGAIN_MILLIS = 10;

    /** How long a reader still waiting after the program's end is left before it is told again. */
    private static final long END_SAID_AGAIN_MILLIS = 50;

    /** Ends a program and everything it started that is still its own. */
    static void end(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    /**
     * Ends a program as {@link #end} does and waits a moment until it is gone, since the caller may
     * delete the folder it ran in next. What it starts until then is ended too: once it is gone,
     * nothing says any more who started that.
     */
    private static void endAndWait(final Process process) {
        end(process);
        final long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(OUTPUT_GRACE_MILLIS);
        while (process.isAlive() && System.nanoTime() < until) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.onExit()
                    .completeOnTimeout(process, LOOKED_AGAIN_MILLIS, TimeUnit.MILLISECONDS)
                    .join();
        }
    }

    private static void joinInput(Thread thread) {
        boolean interrupted = false;
        while (thread.isAlive()) {
            try {
                thread.join();
            } catch (InterruptedException ex) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Waits a while for the output, and then takes what has arrived: a grandchild that inherited it
     * - a helper of git's against an upstream that feeds slowly - kept it open, and waiting for it
     * without a limit held the caller for ever. Its reader ends by itself once the grandchild does.
     */
    private static void finish(
            final Thread outThread,
            final Thread errThread,
            final @org.jspecify.annotations.Nullable Fifo fifo)
            throws InterruptedException {
        final long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(OUTPUT_GRACE_MILLIS);
        while (fifo != null
                && !outThread.join(java.time.Duration.ofMillis(END_SAID_AGAIN_MILLIS))
                && System.nanoTime() < until) {
            fifo.sayTheEndAgain();
        }
        if (fifo == null) {
            outThread.join(OUTPUT_GRACE_MILLIS);
        }
        errThread.join(OUTPUT_GRACE_MILLIS);
    }

    private static void writeInput(Process process, Command command) {
        try (OutputStream in = process.getOutputStream()) {
            if (command.binaryInput() != null) {
                in.write(command.binaryInput());
            } else if (command.input() != null) {
                in.write(command.input().getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ex) {
            // The program closed its input without reading all of it, which it is entitled to do.
        }
    }

    /**
     * Takes lines to a consumer on a thread of its own, so a consumer that is slow or stuck holds
     * neither the program nor what it said, and ends with the run: a grandchild holding the stream
     * open reaches nobody after that. Lines beyond what waits here are lost to the consumer only.
     */
    private static final class Handing {

        private static final int WAITING = 1024;

        private final java.util.concurrent.BlockingQueue<String> waiting =
                new java.util.concurrent.ArrayBlockingQueue<>(WAITING);

        private final java.util.function.Consumer<String> consumer;

        private volatile boolean ended;

        private volatile boolean abandoned;

        private @org.jspecify.annotations.Nullable Thread thread;

        /** Which lines wait at all, so a flood of others cannot displace one. */
        private final java.util.function.Predicate<String> wanted;

        /** What stands for a line too long to hold, or {@code null} for its beginning. */
        private final @org.jspecify.annotations.Nullable String tooLong;

        private Handing(
                final java.util.function.Consumer<String> consumer,
                final java.util.function.Predicate<String> wanted,
                final @org.jspecify.annotations.Nullable String tooLong) {
            this.consumer = consumer;
            this.wanted = wanted;
            this.tooLong = tooLong;
        }

        /** Every line, for a person: a secret cut in two would pass a redaction line by line. */
        private static Handing to(final java.util.function.Consumer<String> consumer) {
            return new Handing(consumer, line -> true, "[a line too long to show]");
        }

        /** The wanted lines, for a program that looks at how each begins. */
        private static Handing of(
                final java.util.function.Predicate<String> wanted,
                final java.util.function.Consumer<String> consumer) {
            return new Handing(consumer, wanted, null);
        }

        private void begin() {
            thread = Thread.ofVirtual().start(this::hand);
        }

        private void offer(final String begun, final boolean cut) {
            final String line = cut && tooLong != null ? tooLong : begun;
            if (!ended && wanted.test(line)) {
                waiting.offer(line);
            }
        }

        private void hand() {
            try {
                while (!abandoned) {
                    final String line =
                            waiting.poll(50, java.util.concurrent.TimeUnit.MILLISECONDS);
                    if (line != null) {
                        take(line);
                    } else if (ended) {
                        return;
                    }
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }

        private void take(final String line) {
            try {
                consumer.accept(line);
            } catch (RuntimeException ex) {
                // Only that line is lost: what the program does is not the consumer's to end.
            }
        }

        /** No line is taken any more, and what still waits has a moment to arrive. */
        private void end() {
            ended = true;
            final Thread running = java.util.Objects.requireNonNull(thread);
            boolean interrupted = Thread.interrupted();
            try {
                running.join(OUTPUT_GRACE_MILLIS);
            } catch (InterruptedException ex) {
                interrupted = true;
            }
            abandoned = true;
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Hands every line of a stream to a consumer on the thread that reads it, in order and whole,
     * so none waits and none is lost. A line longer than the longest held, or a consumer that
     * fails, ends the program and is the run's failure; no line is handed once the run has ended.
     */
    private static final class Streamed {

        /** The longest line held: a program's output may hold no end at all. */
        private static final int LONGEST = 1024 * 1024;

        private final java.util.function.Consumer<String> consumer;

        private final Runnable stop;

        private final java.io.ByteArrayOutputStream line = new java.io.ByteArrayOutputStream();

        private volatile @org.jspecify.annotations.Nullable Exception failure;

        private boolean ended;

        private boolean closed;

        private Streamed(final java.util.function.Consumer<String> consumer, final Runnable stop) {
            this.consumer = consumer;
            this.stop = stop;
        }

        private void take(final byte[] bytes, final int length) {
            for (int index = 0; index < length && failure == null; index++) {
                if (bytes[index] == '\n') {
                    hand();
                } else if (line.size() < LONGEST) {
                    line.write(bytes[index]);
                } else {
                    fail(
                            new IOException(
                                    "a line of its standard output is longer than "
                                            + LONGEST
                                            + " bytes"));
                }
            }
        }

        private void hand() {
            final String said = line.toString(StandardCharsets.UTF_8).replaceAll("\\r$", "");
            line.reset();
            synchronized (this) {
                if (closed) {
                    return;
                }
                try {
                    consumer.accept(said);
                } catch (RuntimeException ex) {
                    fail(ex);
                }
            }
        }

        private void fail(final Exception why) {
            if (failure == null) {
                failure = why;
                stop.run();
            }
        }

        /** The stream has ended: its last line, if it has no end of its own, is handed too. */
        private void end() {
            if (failure == null && line.size() > 0) {
                hand();
            }
            synchronized (this) {
                ended = true;
            }
        }

        /**
         * No line is handed any more.
         *
         * @return Whether the stream had ended by then.
         */
        private synchronized boolean close() {
            closed = true;
            return ended;
        }

        private @org.jspecify.annotations.Nullable Exception failure() {
            return failure;
        }
    }

    /** Reads one stream to the end, keeping whatever it managed to read if the stream breaks. */
    static final class Drain implements Runnable {

        private final InputStream stream;

        private final java.io.ByteArrayOutputStream collected = new java.io.ByteArrayOutputStream();

        /**
         * How much of a stream is kept: its end, which is where a failure says why. Held whole, a
         * hostile server's messages through git could run the daemon out of memory.
         */
        private static final int KEPT = 8 * 1024 * 1024;

        private long cut;

        /**
         * Whether the cut fell inside a line, whose rest then opens what is kept: without its start
         * it lost what said whose words it was, such as a forge's {@code remote:}, so it is not
         * kept.
         */
        private boolean cutMidLine;

        private volatile @org.jspecify.annotations.Nullable String text;

        /** The longest line handed over whole. */
        private static final int LONGEST_LINE = 16 * 1024;

        private final @org.jspecify.annotations.Nullable Handing lines;

        private final java.io.ByteArrayOutputStream line = new java.io.ByteArrayOutputStream();

        private boolean tooLong;

        /** Takes the stream instead of keeping it, or {@code null} when it is kept. */
        private final @org.jspecify.annotations.Nullable Streamed streamed;

        Drain(
                InputStream stream,
                @org.jspecify.annotations.Nullable Handing lines,
                @org.jspecify.annotations.Nullable Streamed streamed) {
            this.stream = stream;
            this.lines = lines;
            this.streamed = streamed;
        }

        /** Whether the start of what was read is no longer kept. */
        private boolean cut() {
            synchronized (collected) {
                return cut > 0;
            }
        }

        private void handOver(final byte[] bytes, final int length) {
            if (lines == null) {
                return;
            }
            for (int index = 0; index < length; index++) {
                if (bytes[index] == '\n') {
                    endOfLine();
                } else if (line.size() < LONGEST_LINE) {
                    line.write(bytes[index]);
                } else {
                    tooLong = true;
                }
            }
        }

        private void endOfLine() {
            final String said = line.toString(StandardCharsets.UTF_8).replaceAll("\\r$", "");
            final boolean cut = tooLong;
            line.reset();
            tooLong = false;
            java.util.Objects.requireNonNull(lines).offer(said, cut);
        }

        @Override
        public void run() {
            try (stream) {
                final byte[] buffer = new byte[8192];
                int read;
                while ((read = stream.read(buffer)) != -1) {
                    if (streamed != null) {
                        streamed.take(buffer, read);
                        continue;
                    }
                    synchronized (collected) {
                        collected.write(buffer, 0, read);
                        if (collected.size() > 2 * KEPT) {
                            final byte[] all = collected.toByteArray();
                            cut += all.length - KEPT;
                            cutMidLine = all[all.length - KEPT - 1] != '\n';
                            collected.reset();
                            collected.write(all, all.length - KEPT, KEPT);
                        }
                    }
                    handOver(buffer, read);
                }
            } catch (IOException ex) {
                // The process is gone. Whatever was read before that is still the best diagnostic
                // available, so this is not turned into a failure of its own.
                //
                // It used to say exactly that and then throw the bytes away: 'readAllBytes' either
                // returns everything or throws, and the catch set the result to the empty string.
                // So a command that died mid-output was reported with no output at all - the one
                // case where the output is worth most. Reading incrementally is what makes the
                // comment above true.
            } finally {
                if (streamed != null) {
                    streamed.end();
                }
                if (lines != null && (line.size() > 0 || tooLong)) {
                    endOfLine();
                }
                text = snapshot();
            }
        }

        /**
         * What was read: all of it once the stream ended, what has arrived so far while something
         * still holds it.
         */
        String text() {
            final String done = text;
            return done != null ? done : snapshot();
        }

        private String snapshot() {
            synchronized (collected) {
                if (cut == 0) {
                    return collected.toString(StandardCharsets.UTF_8);
                }
                final byte[] all = collected.toByteArray();
                int from = 0;
                if (cutMidLine) {
                    while (from < all.length && all[from] != '\n') {
                        from++;
                    }
                    from = Math.min(from + 1, all.length);
                }
                return "["
                        + (cut + from)
                        + " bytes cut before this]\n"
                        + new String(all, from, all.length - from, StandardCharsets.UTF_8);
            }
        }
    }
}
