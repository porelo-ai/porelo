package org.fuin.porelo.wire.adapter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.BoundedCommand;
import org.fuin.porelo.wire.ChosenEnvironment;
import org.fuin.porelo.wire.HostSystem;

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
        return run(executable, wait, DescribeOutput::start);
    }

    /** Starts the adapter with its output read through a pipe of its own. */
    @FunctionalInterface
    interface Starter {
        DescribeOutput start(ProcessBuilder builder, int mostBytes) throws IOException;
    }

    /**
     * Asks an adapter to describe itself, its output read as the starter reads it.
     *
     * @param executable The adapter's file.
     * @param wait How long it may take.
     * @param starter Starts it with its output read.
     * @return What it described, not yet checked against a contract.
     */
    static AdapterDescription run(
            final Path executable, final Duration wait, final Starter starter) {
        final ProcessBuilder builder;
        try {
            builder =
                    new ProcessBuilder(
                            BoundedCommand.toHold(
                                    BoundedCommand.ADAPTER,
                                    DescribeOutput.inOwnSession(
                                            executable.toString(), "describe")));
        } catch (IOException ex) {
            throw new Failed(executable + " does not start: " + ex.getMessage());
        }
        builder.environment().clear();
        builder.environment().putAll(ChosenEnvironment.base(System.getenv()));
        builder.redirectError(ProcessBuilder.Redirect.DISCARD)
                .redirectInput(HostSystem.current().nullDevice());
        final long deadline = System.nanoTime() + wait.toNanos();
        final DescribeOutput output;
        try {
            output = starter.start(builder, MOST_BYTES);
        } catch (IOException ex) {
            throw new Failed(executable + " does not start: " + ex.getMessage());
        } catch (IllegalStateException ex) {
            // No pipe to read it through: this adapter fails, loudly, and the others are asked.
            throw new Failed(executable + " cannot be asked: " + ex.getMessage());
        }
        try (output) {
            final byte[] read =
                    output.read(deadline)
                            .orElseThrow(
                                    () ->
                                            new Failed(
                                                    executable
                                                            + " did not describe itself within "
                                                            + wait.toSeconds()
                                                            + " seconds"));
            if (read.length > MOST_BYTES) {
                throw new AdapterRefused(
                        AdapterRefused.Reason.DESCRIBE_MALFORMED,
                        "The adapter "
                                + executable
                                + " described itself with more than "
                                + MOST_BYTES
                                + " bytes: too large");
            }
            if (!output.ended(deadline)) {
                throw new Failed(
                        executable
                                + " did not describe itself within "
                                + wait.toSeconds()
                                + " seconds");
            }
            if (output.exitValue() != 0) {
                throw new Failed(
                        executable + " did not describe itself (exit " + output.exitValue() + ")");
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
            output.succeeded();
            return description;
        } catch (IOException ex) {
            throw new Failed(executable + " did not describe itself: " + ex);
        } catch (IllegalStateException ex) {
            // Its pipe could not be removed after it: what it said is not taken.
            throw new Failed(executable + " did not describe itself: " + ex.getMessage());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new Failed(executable + " was not waited for");
        }
    }
}
