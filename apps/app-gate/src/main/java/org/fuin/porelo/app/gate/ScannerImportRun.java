package org.fuin.porelo.app.gate;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.fuin.porelo.app.account.HelperEnvironment;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.build.api.review.ScannerBounds;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.Scope;
import org.fuin.porelo.gate.review.ScannerRefused;
import org.fuin.porelo.gate.review.ScannerSarifImport;
import org.fuin.porelo.gate.review.ScannerTarget;
import org.jspecify.annotations.Nullable;

/** One bounded child with streamed stdin, bounded stdout, and cancellation by closing. */
public final class ScannerImportRun implements AutoCloseable {
    private final List<String> executable;
    private final Duration wall;
    private volatile @Nullable Process process;
    private volatile @Nullable InputStream input;
    private volatile boolean closed;
    private final java.util.function.Function<String, @Nullable String> environment;
    private volatile long pid;
    private volatile int exitCode = -1;
    private volatile int receivedPages;
    private final java.util.concurrent.CompletableFuture<Long> firstPage =
            new java.util.concurrent.CompletableFuture<>();

    ScannerImportRun() {
        this(List.of(localPorelo()), Duration.ofSeconds(15), System::getenv);
    }

    private static String localPorelo() {
        try {
            return resolvedBinary(PoreloBinary.path()).toString();
        } catch (IOException ex) {
            throw new IllegalStateException("local Porelo binary is unavailable");
        }
    }

    static Path resolvedBinary(String candidate) throws IOException {
        final Path path = Path.of(candidate);
        if (path.getParent() == null) {
            throw new IOException("local Porelo binary is unavailable");
        }
        final Path resolved = path.toAbsolutePath().toRealPath();
        if (!Files.isRegularFile(resolved) || !Files.isExecutable(resolved)) {
            throw new IOException("local Porelo binary is unavailable");
        }
        return resolved;
    }

    /**
     * A test supplies a direct Java argv prefix, never a shell launcher. The build turns task
     * scopes off for every unit test; this worker's scope is required, so its test reads the
     * environment without that switch and runs where a user manager makes one, or skips where none
     * does.
     */
    ScannerImportRun(List<String> executable, Duration wall) {
        this(executable, wall, name -> Scope.SWITCH.equals(name) ? null : System.getenv(name));
    }

    private ScannerImportRun(
            List<String> executable,
            Duration wall,
            java.util.function.Function<String, @Nullable String> environment) {
        this.executable = List.copyOf(executable);
        this.wall = wall;
        this.environment = environment;
    }

    long pid() {
        return pid;
    }

    int exitCode() {
        return exitCode;
    }

    int receivedPages() {
        return receivedPages;
    }

    java.util.concurrent.CompletableFuture<Long> firstPage() {
        return firstPage;
    }

    static List<String> arguments(List<String> executable, ScannerTarget target) {
        final List<String> command = new ArrayList<>(executable);
        command.addAll(
                List.of(
                        ScannerImportWorker.MODE,
                        "--import",
                        target.id(),
                        "--scanner",
                        target.scanner().id(),
                        "--repository",
                        target.repository(),
                        "--head",
                        target.head(),
                        "--root",
                        target.root().toString(),
                        "--protocol",
                        "1"));
        return command;
    }

    void run(ScannerTarget target, InputStream source, Consumer<byte[]> pages) throws IOException {
        final long deadline = System.nanoTime() + wall.toNanos();
        final Path prlimit = Path.of("/usr/bin/prlimit");
        if (!Files.isExecutable(prlimit)) {
            throw new ScannerRefused("limits");
        }
        // No core file: a worker the CPU limit ends by SIGXCPU must not dump the report it held.
        final List<String> command =
                new ArrayList<>(List.of(prlimit.toString(), "--cpu=5:5", "--core=0:0", "--"));
        command.addAll(arguments(executable, target));
        final String unit = "porelo-scanner-import-" + java.util.UUID.randomUUID() + ".scope";
        final List<String> scoped;
        try {
            scoped =
                    Scope.required(
                            "porelo scanner import",
                            unit,
                            command,
                            List.of(
                                    "MemoryMax=268435456",
                                    "MemorySwapMax=0",
                                    "OOMPolicy=kill",
                                    "CPUQuota=100%",
                                    "TasksMax=64"),
                            environment);
        } catch (IllegalStateException ex) {
            throw new ScannerRefused("limits");
        }
        final ProcessBuilder builder = worker(scoped);
        final Process child;
        synchronized (this) {
            if (closed) {
                throw new ScannerRefused("cancelled");
            }
            child = builder.start();
            process = child;
            input = source;
            pid = child.pid();
        }
        final AtomicReference<IOException> failure = new AtomicReference<>();
        final ByteArrayOutputStream diagnostic = new ByteArrayOutputStream();
        final List<Thread> pumps = new ArrayList<>(3);
        // Started inside the try: a thread that cannot start still leaves the child to finally.
        try {
            pumps.add(Thread.ofVirtual().start(() -> pump(source, child, failure)));
            pumps.add(
                    Thread.ofVirtual()
                            .start(
                                    () -> {
                                        try (final var stream = child.getInputStream()) {
                                            output(
                                                    stream,
                                                    page -> {
                                                        pages.accept(page);
                                                        receivedPages++;
                                                        firstPage.complete(child.pid());
                                                    });
                                        } catch (IOException | RuntimeException ex) {
                                            fail(failure, refusal(ex, "output"), child);
                                        }
                                    }));
            pumps.add(
                    Thread.ofVirtual()
                            .start(
                                    () -> {
                                        try (final var stream = child.getErrorStream()) {
                                            final byte[] buffer = new byte[1024];
                                            int read;
                                            while ((read = stream.read(buffer)) >= 0) {
                                                if (diagnostic.size() + read > 8192) {
                                                    fail(
                                                            failure,
                                                            new ScannerRefused("output"),
                                                            child);
                                                    break;
                                                }
                                                diagnostic.write(buffer, 0, read);
                                            }
                                        } catch (IOException | RuntimeException ex) {
                                            fail(failure, new ScannerRefused("output"), child);
                                        }
                                    }));
            if (!child.waitFor(remaining(deadline), TimeUnit.NANOSECONDS)) {
                throw new ScannerRefused("timeout");
            }
            exitCode = child.exitValue();
            for (final Thread pump : pumps) {
                join(pump, deadline);
            }
            if (System.nanoTime() > deadline) {
                throw new ScannerRefused("timeout");
            }
            if (closed) {
                throw new ScannerRefused("cancelled");
            }
            final IOException failed = failure.get();
            if (child.exitValue() != 0) {
                final List<String> reasons =
                        diagnostic
                                .toString(StandardCharsets.UTF_8)
                                .lines()
                                .map(String::strip)
                                .filter(
                                        java.util.Set.of(
                                                        "json",
                                                        "runs",
                                                        "results",
                                                        "input-bytes",
                                                        "execution-failed",
                                                        "limits",
                                                        "arguments",
                                                        "output")
                                                ::contains)
                                .distinct()
                                .toList();
                // A scope launcher can add its own diagnostics; only a fixed worker rule qualifies.
                if (reasons.size() == 1) {
                    throw new ScannerRefused(reasons.getFirst());
                }
                if (failed != null) {
                    throw failed;
                }
                throw new ScannerRefused("worker-failed");
            }
            if (failed != null) {
                throw failed;
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ScannerRefused("cancelled");
        } finally {
            firstPage.completeExceptionally(new IOException("worker ended before its first page"));
            try {
                cleanup(child, source, List.copyOf(pumps));
            } finally {
                ended(unit);
                synchronized (this) {
                    process = null;
                    input = null;
                }
            }
        }
    }

    /**
     * Copies the report to the child's standard input. A refused or failed read of the report kills
     * the child while its pipe is still open: closing the pipe first would hand the child a clean
     * end of input after a truncated report, which it could publish as complete. A failed write
     * only counts while the child lives, since a worker that refused the report on its own closes
     * its end and names its own rule. Any other throwable, an unchecked exception or an error from
     * the source included, kills the child too before the pipe closes.
     */
    private static void pump(
            InputStream source, Process child, AtomicReference<IOException> failure) {
        final OutputStream pipe = child.getOutputStream();
        boolean ended = false;
        try {
            final InputStream report = ScannerSarifImport.bounded(source);
            final byte[] buffer = new byte[8192];
            while (true) {
                final int read = report.read(buffer);
                if (read < 0) {
                    ended = true;
                    break;
                }
                try {
                    pipe.write(buffer, 0, read);
                } catch (IOException ex) {
                    if (child.isAlive()) {
                        fail(failure, new ScannerRefused("input"), child);
                    }
                    return;
                }
            }
        } catch (Throwable ex) {
            fail(failure, refusal(ex, "input"), child);
        } finally {
            try {
                pipe.close();
            } catch (IOException ex) {
                if (ended && child.isAlive()) {
                    fail(failure, new ScannerRefused("input"), child);
                }
            }
        }
    }

    /** The refusal a failure carries, however it was wrapped, or the fixed word given. */
    private static ScannerRefused refusal(Throwable failure, String otherwise) {
        if (failure instanceof ScannerRefused refused) {
            return refused;
        }
        if (failure instanceof UncheckedIOException wrapped
                && wrapped.getCause() instanceof ScannerRefused refused) {
            return refused;
        }
        return new ScannerRefused(otherwise);
    }

    /**
     * The worker's process, started from the chosen environment alone: nothing else of the
     * caller's, such as a token or a Porelo switch, reaches the process that reads the report.
     */
    static ProcessBuilder worker(List<String> command) {
        return builder(HelperEnvironment.traced(Command.of(command), "porelo"));
    }

    private static ProcessBuilder builder(Command chosen) {
        final ProcessBuilder builder = new ProcessBuilder(chosen.arguments());
        builder.environment().clear();
        builder.environment().putAll(chosen.environment());
        return builder;
    }

    /**
     * Stops the worker's scope by its name once the worker is gone: systemd leaves a scope empty
     * and active when its command was killed before it was moved there. A scope already gone is no
     * failure.
     */
    private static void ended(final String unit) {
        try {
            final Process stop =
                    builder(
                                    HelperEnvironment.chosen(
                                            Command.of(
                                                    "/usr/bin/systemctl",
                                                    "--user",
                                                    "stop",
                                                    "--no-block",
                                                    unit)))
                            .redirectErrorStream(true)
                            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                            .start();
            if (!stop.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                stop.destroyForcibly();
            }
        } catch (IOException ex) {
            // No systemctl: no scope was made either, as the required scope needs the manager.
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static void cleanup(Process child, InputStream source, List<Thread> pumps)
            throws IOException {
        boolean interrupted = Thread.interrupted();
        IOException failure = null;
        try {
            try {
                stop(child);
            } catch (IOException ex) {
                failure = ex;
            }
            for (final java.io.Closeable stream :
                    List.of(
                            source,
                            child.getOutputStream(),
                            child.getInputStream(),
                            child.getErrorStream())) {
                try {
                    stream.close();
                } catch (IOException ex) {
                    if (failure == null) {
                        failure = ex;
                    }
                }
            }
            pumps.forEach(Thread::interrupt);
            final long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
            for (final Thread pump : pumps) {
                try {
                    join(pump, deadline);
                } catch (InterruptedException ex) {
                    interrupted = true;
                } catch (ScannerRefused ex) {
                    if (failure == null) {
                        failure = new IOException("worker pump did not terminate");
                    }
                }
            }
            if (failure != null) {
                throw failure;
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static long remaining(long deadline) {
        return Math.max(0, deadline - System.nanoTime());
    }

    private static void join(Thread thread, long deadline)
            throws InterruptedException, ScannerRefused {
        final long nanos = remaining(deadline);
        if (nanos > 0) {
            thread.join(Duration.ofNanos(nanos));
        }
        if (thread.isAlive()) {
            throw new ScannerRefused("timeout");
        }
    }

    private static void output(InputStream stream, Consumer<byte[]> pages) throws IOException {
        final ByteArrayOutputStream line = new ByteArrayOutputStream();
        final byte[] buffer = new byte[8192];
        long total = 0;
        int count = 0;
        int read;
        while ((read = stream.read(buffer)) >= 0) {
            total += read;
            if (total > ScannerBounds.OUTPUT_BYTES) {
                throw new ScannerRefused("output");
            }
            for (int i = 0; i < read; i++) {
                if (buffer[i] == '\n') {
                    if (line.size() == 0 || ++count > ScannerBounds.PAGES) {
                        throw new ScannerRefused("output");
                    }
                    pages.accept(line.toByteArray());
                    line.reset();
                } else {
                    if (line.size() >= ScannerBounds.PAGE_BYTES) {
                        throw new ScannerRefused("output");
                    }
                    line.write(buffer[i]);
                }
            }
        }
        if (line.size() != 0 || count == 0) {
            throw new ScannerRefused("output");
        }
    }

    private static void fail(
            AtomicReference<IOException> failure, IOException exception, Process child) {
        failure.compareAndSet(null, exception);
        child.descendants().forEach(ProcessHandle::destroyForcibly);
        child.destroyForcibly();
    }

    private static void stop(Process child) throws IOException {
        final var descendants = child.descendants().toList();
        descendants.forEach(ProcessHandle::destroyForcibly);
        if (child.isAlive()) {
            child.destroyForcibly();
        }
        boolean interrupted = Thread.interrupted();
        try {
            if (!child.waitFor(2, TimeUnit.SECONDS)) {
                throw new IOException("worker did not terminate");
            }
            final var ended =
                    java.util.concurrent.CompletableFuture.allOf(
                            descendants.stream()
                                    .map(ProcessHandle::onExit)
                                    .toArray(java.util.concurrent.CompletableFuture<?>[]::new));
            try {
                ended.get(2, TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException
                    | java.util.concurrent.TimeoutException ex) {
                throw new IOException("worker descendant did not terminate");
            }
        } catch (InterruptedException ex) {
            interrupted = true;
            throw new IOException("worker termination interrupted");
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public void close() throws IOException {
        final Process child;
        final InputStream source;
        synchronized (this) {
            closed = true;
            child = process;
            source = input;
        }
        try {
            if (child != null) {
                stop(child);
            }
        } finally {
            if (source != null) {
                source.close();
            }
        }
    }
}
