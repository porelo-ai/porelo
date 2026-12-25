package org.fuin.porelo.core.process;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/**
 * Hands each line of the step log to the user's systemd journal, one entry a line, through {@code
 * logger --journald}.
 *
 * <p>It never fails what it reports on and never holds it up for long: a line that cannot be handed
 * over is lost. {@code logger} is started here and not through {@link ProcessCommandRunner}, which
 * exports a span and a measure of every program it runs.
 */
public final class StepJournal implements Consumer<String> {

    /** What the journal finds these entries by. */
    public static final String IDENTIFIER = "porelo-steps";

    /** How long one line may take. */
    static final Duration LIMIT = Duration.ofSeconds(1);

    /** How long no line is tried after one that ran out of time or found no program. */
    static final Duration PAUSE = Duration.ofMinutes(1);

    private static final List<String> LOGGER = List.of("logger", "--journald");

    /** The journal's number for the level debug. */
    private static final int DEBUG = 7;

    /** Starts the program that takes the entry on its standard input. */
    @FunctionalInterface
    interface Starter {

        /**
         * Starts it.
         *
         * @return The program.
         * @throws IOException When it cannot be started.
         */
        Process start() throws IOException;
    }

    private final Starter starter;

    private final LongSupplier nanos;

    /** Since when no line is tried, or {@code null} while each is. */
    private final AtomicReference<@Nullable Long> pausedAt = new AtomicReference<>();

    /** Creates one that writes to the journal of the user this process runs as. */
    public StepJournal() {
        this(
                () ->
                        new ProcessBuilder(LOGGER)
                                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                                .redirectError(ProcessBuilder.Redirect.DISCARD)
                                .start(),
                System::nanoTime);
    }

    /**
     * Creates one over another starter.
     *
     * @param starter Starts the program.
     * @param nanos A clock that never goes back, in nanoseconds.
     */
    StepJournal(final Starter starter, final LongSupplier nanos) {
        this.starter = starter;
        this.nanos = nanos;
    }

    /** {@inheritDoc} */
    @Override
    public void accept(final String line) {
        final long now = nanos.getAsLong();
        final Long paused = pausedAt.get();
        if (paused != null && now - paused < PAUSE.toNanos()) {
            return;
        }
        // The last line of a step that was called off is written by an interrupted thread, whose
        // every wait ends at once.
        boolean interrupted = Thread.interrupted();
        Process program = null;
        try {
            program = starter.start();
            handOver(program, line);
            final long until = now + LIMIT.toNanos();
            while (true) {
                try {
                    final boolean ended =
                            program.waitFor(until - nanos.getAsLong(), TimeUnit.NANOSECONDS);
                    pausedAt.set(ended ? null : Long.valueOf(nanos.getAsLong()));
                    break;
                } catch (final InterruptedException ex) {
                    interrupted = true;
                }
            }
        } catch (final IOException ex) {
            pausedAt.set(nanos.getAsLong());
        } finally {
            if (program != null && program.isAlive()) {
                program.destroyForcibly();
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** One entry's fields; a line has no line break, so it can add none. */
    private static void handOver(final Process program, final String line) throws IOException {
        try (OutputStream entry = program.getOutputStream()) {
            entry.write(
                    ("MESSAGE="
                                    + line
                                    + "\nSYSLOG_IDENTIFIER="
                                    + IDENTIFIER
                                    + "\nPRIORITY="
                                    + DEBUG
                                    + "\n")
                            .getBytes(StandardCharsets.UTF_8));
        } catch (final IOException ex) {
            // It ended without reading, as on a machine without a journal: how it ended says it.
        }
    }
}
