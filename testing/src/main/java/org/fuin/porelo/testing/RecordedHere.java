package org.fuin.porelo.testing;

import java.io.OutputStream;
import java.io.PrintStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.jspecify.annotations.Nullable;

/** This process's telemetry kept in memory while a test runs, and put back when it is closed. */
public final class RecordedHere implements AutoCloseable {

    private static final Duration WITHIN = Duration.ofSeconds(10);

    private final TelemetryInMemory telemetry;

    private final Telemetry before;

    /** Records, and prints no line anywhere. */
    public RecordedHere() {
        this(new PrintStream(OutputStream.nullOutputStream()));
    }

    /**
     * Records.
     *
     * @param printed Where the lines of the log are printed.
     */
    public RecordedHere(final PrintStream printed) {
        telemetry = TelemetryInMemory.service("test", "1", Map.of(), printed);
        before = RunningTelemetry.install(telemetry);
    }

    /**
     * Starts a span, which is current until it is closed.
     *
     * @return The span.
     */
    public Span span() {
        return telemetry.span("work").start();
    }

    /**
     * Returns the spans closed so far.
     *
     * @return Them.
     */
    public List<TelemetryInMemory.FinishedSpan> spans() {
        return telemetry.spans();
    }

    /**
     * Returns what the measures hold.
     *
     * @return It.
     */
    public List<TelemetryInMemory.Measured> measures() {
        return telemetry.measures();
    }

    /**
     * Returns what a collector would have received of the log.
     *
     * @return The lines, each with its trace.
     */
    public List<TelemetryInMemory.ExportedLine> lines() {
        return telemetry.lines();
    }

    /**
     * Returns the first span with a name, waiting for it: a served call's is closed after its
     * answer was sent.
     *
     * @param name The span's name.
     * @return The span.
     * @throws InterruptedException If the wait is interrupted.
     */
    public TelemetryInMemory.FinishedSpan finished(final String name) throws InterruptedException {
        return finished(name, null);
    }

    /**
     * Returns the first span with a name and a kind as {@link #finished(String)} does: a call from
     * this process to itself has a client's and a server's span of one name.
     *
     * @param name The span's name.
     * @param kind Its kind, or {@code null} for any.
     * @return The span.
     * @throws InterruptedException If the wait is interrupted.
     */
    public TelemetryInMemory.FinishedSpan finished(
            final String name, final TelemetryInMemory.@Nullable Kind kind)
            throws InterruptedException {
        final long end = System.nanoTime() + WITHIN.toNanos();
        while (System.nanoTime() < end) {
            for (final TelemetryInMemory.FinishedSpan each : telemetry.spans()) {
                if (each.name().equals(name) && (kind == null || each.kind() == kind)) {
                    return each;
                }
            }
            Thread.sleep(10);
        }
        throw new AssertionError(
                "no span "
                        + name
                        + " among "
                        + telemetry.spans().stream()
                                .map(TelemetryInMemory.FinishedSpan::name)
                                .toList());
    }

    @Override
    public void close() {
        RunningTelemetry.install(before);
        telemetry.close();
    }
}
