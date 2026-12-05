package org.fuin.porelo.wire.adapter;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.fuin.porelo.wire.ChosenEnvironment;
import org.fuin.porelo.wire.Json;

/**
 * Runs an adapter's {@code describe} mode and reads its answer: the chosen environment, its own
 * session so that everything it forks ends with it, a bounded answer and a bounded time.
 */
final class Describe {

    /** The most bytes of a describe Porelo reads. */
    static final int MOST_BYTES = 64 * 1024;

    /** A describe that could not be had, which may pass: not kept. */
    static final class Failed extends RuntimeException {

        private static final long serialVersionUID = 1L;

        Failed(final String message) {
            super(message);
        }
    }

    private Describe() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Asks an adapter to describe itself.
     *
     * @param executable The adapter's file.
     * @param wait How long it may take.
     * @return What it described, not yet checked against a contract.
     * @throws AdapterRefused When the answer is no describe.
     * @throws Failed When it does not run, answer in time or end well.
     */
    static AdapterDescription run(final Path executable, final Duration wait) {
        final Process process;
        try {
            final ProcessBuilder builder =
                    new ProcessBuilder(inOwnSession(executable.toString(), "describe"));
            builder.environment().clear();
            builder.environment().putAll(ChosenEnvironment.base(System.getenv()));
            process =
                    builder.redirectError(ProcessBuilder.Redirect.DISCARD)
                            .redirectInput(
                                    ProcessBuilder.Redirect.from(Path.of("/dev/null").toFile()))
                            .start();
        } catch (IOException ex) {
            throw new Failed(executable + " does not start: " + ex.getMessage());
        }
        final Set<ProcessHandle> started = new LinkedHashSet<>();
        boolean ended = false;
        final long deadline = System.nanoTime() + wait.toNanos();
        final CompletableFuture<byte[]> reading = new CompletableFuture<>();
        Thread.ofVirtual()
                .start(
                        () -> {
                            try (InputStream in = process.getInputStream()) {
                                reading.complete(in.readNBytes(MOST_BYTES + 1));
                            } catch (IOException ex) {
                                reading.completeExceptionally(ex);
                            }
                        });
        try {
            byte[] read = null;
            while (read == null) {
                process.descendants().forEach(started::add);
                final long left = deadline - System.nanoTime();
                if (left <= 0) {
                    throw new Failed(
                            executable
                                    + " did not describe itself within "
                                    + wait.toSeconds()
                                    + " seconds");
                }
                try {
                    read =
                            reading.get(
                                    Math.min(left, TimeUnit.MILLISECONDS.toNanos(50)),
                                    TimeUnit.NANOSECONDS);
                } catch (TimeoutException ex) {
                    // Looked at again.
                }
            }
            if (read.length > MOST_BYTES) {
                throw new AdapterRefused(
                        AdapterRefused.Reason.DESCRIBE_MALFORMED,
                        "The adapter "
                                + executable
                                + " described itself with more than "
                                + MOST_BYTES
                                + " bytes: too large");
            }
            if (!process.waitFor(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)) {
                throw new Failed(
                        executable
                                + " did not describe itself within "
                                + wait.toSeconds()
                                + " seconds");
            }
            if (process.exitValue() != 0) {
                throw new Failed(
                        executable + " did not describe itself (exit " + process.exitValue() + ")");
            }
            final Object parsed;
            try {
                parsed = Json.parseExact(new String(read, StandardCharsets.UTF_8).strip());
            } catch (RuntimeException ex) {
                throw new AdapterRefused(
                        AdapterRefused.Reason.DESCRIBE_MALFORMED,
                        "The adapter " + executable + " described itself with no JSON");
            }
            if (!(parsed instanceof Map<?, ?> answer)) {
                throw new AdapterRefused(
                        AdapterRefused.Reason.DESCRIBE_MALFORMED,
                        "The adapter " + executable + " described itself with no JSON object");
            }
            final AdapterDescription description =
                    AdapterDescription.parse(answer, executable.toString());
            ended = true;
            return description;
        } catch (ExecutionException ex) {
            throw new Failed(
                    executable + " did not describe itself: " + String.valueOf(ex.getCause()));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new Failed(executable + " was not waited for");
        } finally {
            process.descendants().forEach(started::add);
            started.forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            if (!ended) {
                endSession(process.pid());
            }
            try {
                process.getInputStream().close();
            } catch (IOException ex) {
                // Closed to free the reader; the process is gone either way.
            }
        }
    }

    /** Runs a program as the leader of a session of its own where there is a {@code setsid}. */
    static List<String> inOwnSession(final String... command) {
        final Path setsid = Path.of("/usr/bin/setsid");
        final List<String> all = new ArrayList<>();
        if (Files.isExecutable(setsid)) {
            all.add(setsid.toString());
        }
        all.addAll(List.of(command));
        return all;
    }

    private static void endSession(final long leader) {
        try {
            new ProcessBuilder("kill", "-KILL", "--", "-" + leader)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start()
                    .waitFor(2, TimeUnit.SECONDS);
        } catch (IOException ex) {
            // Nothing more can be done; the process itself was ended.
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
