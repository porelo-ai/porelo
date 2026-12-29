package org.fuin.porelo.host;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.SystemProgram;
import org.jspecify.annotations.Nullable;

/** Runs checked programs without a shell or an inherited environment. */
final class HostPrograms {
    static final String HOST_PATH = "/usr/sbin:/usr/bin:/sbin:/bin";
    static final Map<String, String> ENVIRONMENT = Map.of("PATH", HOST_PATH, "LANG", "C.UTF-8");

    /**
     * Given to every systemd-run, so the program it starts gets its arguments as they are: since
     * systemd 254 the service manager expands {@code $VAR}, {@code ${VAR}} and {@code $$} in a
     * transient unit's command without it. A systemd-run that does not know the option refuses to
     * start the unit, so nothing runs with changed arguments.
     *
     * <p>Porelo's own copy is {@code Scope.VERBATIM} in {@code porelo-core-process}, of which this
     * module uses only the process identities; the two must be the same text, and {@code
     * SystemdRunVerbatimTest} fails when a class that starts systemd-run leaves the option out.
     */
    static final String SYSTEMD_RUN_VERBATIM = "--expand-environment=no";

    private final Duration timeout;
    private final int maximumBytes;
    private final Function<String, Path> programs;

    /** A host program's limit when its caller names none. */
    static final Duration TIMEOUT = Duration.ofSeconds(10);

    /**
     * Runs host programs under the host's time factors.
     *
     * @param limits The factors this run of porelo-host read from its host configuration.
     */
    HostPrograms(LimitFactors limits) {
        this(limits.machines(TIMEOUT), 65536);
    }

    HostPrograms(Duration timeout, int maximumBytes) {
        this(timeout, maximumBytes, HostPrograms::program);
    }

    HostPrograms(Duration timeout, int maximumBytes, Function<String, Path> programs) {
        if (timeout.isNegative() || maximumBytes < 1 || maximumBytes == Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "Expected a nonnegative timeout and bounded output limit");
        }
        this.timeout = timeout;
        this.maximumBytes = maximumBytes;
        this.programs = programs;
    }

    record Result(int exitCode, String output, String error) {
        Result(int exitCode, String output) {
            this(exitCode, output, "");
        }

        /** What the program said of its failure, to go on a refusal: its own words in one line. */
        String words() {
            final String said = FollowContext.printable(error).strip().replaceAll(" {2,}", " ");
            return said.isEmpty()
                    ? ""
                    : ": " + (said.length() > 500 ? said.substring(0, 500) + " ..." : said);
        }

        @Override
        public String toString() {
            return "Result[exitCode=" + exitCode + ", output withheld]";
        }
    }

    Result run(List<String> argv) throws IOException {
        return run(argv, new ByteArrayInputStream(new byte[0]), null, ENVIRONMENT, null, () -> {});
    }

    Result run(List<String> argv, byte[] input, Map<String, String> environment)
            throws IOException {
        return run(argv, new ByteArrayInputStream(input), null, environment, null, () -> {});
    }

    Result transfer(
            List<String> argv,
            InputStream input,
            OutputStream output,
            Map<String, String> environment)
            throws IOException {
        return run(argv, input, output, environment, null, () -> {});
    }

    Result watch(
            List<String> argv,
            Map<String, String> environment,
            Runnable started,
            Consumer<String> lines)
            throws IOException {
        return run(argv, new ByteArrayInputStream(new byte[0]), null, environment, lines, started);
    }

    private Result run(
            List<String> argv,
            InputStream input,
            @Nullable OutputStream outputStream,
            Map<String, String> environment,
            @Nullable Consumer<String> lines,
            Runnable started)
            throws IOException {
        if (argv.isEmpty()) {
            throw new IllegalArgumentException("Expected a program and its arguments");
        }
        final String name = argv.getFirst();
        final Path program;
        try {
            program = programs.apply(name);
        } catch (UncheckedIOException ex) {
            if (ex.getCause() instanceof SystemProgram.Missing) {
                throw new IOException(ex.getCause().getMessage(), ex.getCause());
            }
            throw ex.getCause();
        }
        final List<String> command = new ArrayList<>(argv);
        command.set(0, program.toString());
        final ProcessBuilder builder =
                new ProcessBuilder(command)
                        .directory(Path.of("/").toFile())
                        // Read stderr apart and bounded: an NSS warning is no part of its answer.
                        .redirectErrorStream(false);
        builder.environment().clear();
        builder.environment().putAll(environment);
        final Process process = builder.start();
        final var scanned = new java.util.concurrent.CountDownLatch(1);
        final FutureTask<byte[]> output =
                new FutureTask<>(
                        () -> {
                            scanned.await();
                            if (outputStream == null) {
                                return read(process.getInputStream(), lines);
                            }
                            try (var pipe = process.getInputStream()) {
                                pipe.transferTo(outputStream);
                            }
                            return new byte[0];
                        });
        final Thread reader = Thread.ofVirtual().name("porelo-host-output").start(output);
        final FutureTask<byte[]> errors =
                new FutureTask<>(
                        () -> read(process.getErrorStream(), Math.min(maximumBytes, 1024 * 1024)));
        final Thread errorReader = Thread.ofVirtual().name("porelo-host-errors").start(errors);
        final FutureTask<Void> feed =
                new FutureTask<>(
                        () -> {
                            try (var pipe = process.getOutputStream()) {
                                input.transferTo(pipe);
                            }
                            return null;
                        });
        final Thread writer = Thread.ofVirtual().name("porelo-host-input").start(feed);
        final Set<ProcessHandle> descendants = new HashSet<>();
        try {
            try {
                started.run();
            } finally {
                scanned.countDown();
            }
            // Zero preserves a caller's lifetime where the predecessor imposes no deadline.
            final long deadline = timeout.isZero() ? 0 : System.nanoTime() + timeout.toNanos();
            while (process.isAlive()) {
                if (output.isDone()) output.get(remaining(deadline), TimeUnit.NANOSECONDS);
                if (errors.isDone()) errors.get(remaining(deadline), TimeUnit.NANOSECONDS);
                process.descendants().forEach(descendants::add);
                if (deadline != 0 && System.nanoTime() >= deadline) {
                    throw new TimeoutException();
                }
                process.waitFor(10, TimeUnit.MILLISECONDS);
            }
            if (errors.isDone()) errors.get(remaining(deadline), TimeUnit.NANOSECONDS);
            final byte[] bytes = output.get(remaining(deadline), TimeUnit.NANOSECONDS);
            if (!process.waitFor(remaining(deadline), TimeUnit.NANOSECONDS)) {
                throw new TimeoutException();
            }
            try {
                feed.get(remaining(deadline), TimeUnit.NANOSECONDS);
            } catch (ExecutionException ex) {
                if (process.exitValue() == 0 || !(ex.getCause() instanceof IOException)) {
                    throw ex;
                }
                // A child may refuse before reading stdin; its refusal remains the verdict.
            }
            final byte[] stderr = errors.get(remaining(deadline), TimeUnit.NANOSECONDS);
            try {
                return new Result(
                        process.exitValue(),
                        new String(bytes, StandardCharsets.UTF_8),
                        new String(stderr, StandardCharsets.UTF_8));
            } finally {
                java.util.Arrays.fill(bytes, (byte) 0);
                java.util.Arrays.fill(stderr, (byte) 0);
            }
        } catch (TimeoutException ex) {
            throw new IOException("Host program exceeded its timeout", ex);
        } catch (ExecutionException ex) {
            throw new IOException("Host program output could not be read within its limit", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Host program interrupted", ex);
        } finally {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            descendants.forEach(
                    child -> {
                        if (child.isAlive()) {
                            child.destroyForcibly();
                        }
                    });
            process.destroyForcibly();
            output.cancel(true);
            errors.cancel(true);
            feed.cancel(true);
            reader.interrupt();
            errorReader.interrupt();
            writer.interrupt();
            process.getInputStream().close();
            process.getErrorStream().close();
        }
    }

    static Path program(String name) {
        return Path.of(name).isAbsolute()
                ? SystemProgram.at(Path.of(name))
                : SystemProgram.find(
                        name, java.util.Arrays.stream(HOST_PATH.split(":")).map(Path::of).toList());
    }

    static String failureKind(IOException failure) {
        return timedOut(failure) ? "TimeoutExpired" : "OSError";
    }

    static boolean timedOut(IOException failure) {
        return failure.getCause() instanceof TimeoutException;
    }

    private byte[] read(InputStream stream, @Nullable Consumer<String> lines) throws IOException {
        try (stream) {
            if (lines != null) {
                final ByteArrayOutputStream all = new ByteArrayOutputStream();
                final ByteArrayOutputStream line = new ByteArrayOutputStream();
                int value;
                while ((value = stream.read()) >= 0) {
                    if (all.size() >= maximumBytes)
                        throw new IOException("Host program exceeded its output limit");
                    all.write(value);
                    if (value == '\n') {
                        lines.accept(line.toString(StandardCharsets.UTF_8));
                        line.reset();
                    } else line.write(value);
                }
                if (line.size() > 0) lines.accept(line.toString(StandardCharsets.UTF_8));
                return all.toByteArray();
            }
            return read(stream, maximumBytes);
        }
    }

    private static byte[] read(InputStream stream, int maximum) throws IOException {
        try (stream) {
            final byte[] bytes = stream.readNBytes(maximum + 1);
            if (bytes.length > maximum)
                throw new IOException("Host program exceeded its output limit");
            return bytes;
        }
    }

    private static long remaining(long deadline) throws TimeoutException {
        if (deadline == 0) {
            return Long.MAX_VALUE;
        }
        final long nanos = deadline - System.nanoTime();
        if (nanos <= 0) {
            throw new TimeoutException();
        }
        return nanos;
    }
}
