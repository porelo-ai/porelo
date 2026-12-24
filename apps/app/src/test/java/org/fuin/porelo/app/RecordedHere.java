package org.fuin.porelo.app;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.Map;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.telemetry.TelemetryInMemory;

/** This process's telemetry kept in memory while a test runs, and put back when it is closed. */
public final class RecordedHere implements AutoCloseable {

    private final TelemetryInMemory telemetry =
            TelemetryInMemory.service(
                    "test", "1", Map.of(), new PrintStream(OutputStream.nullOutputStream()));

    private final Telemetry before = RunningTelemetry.install(telemetry);

    /**
     * Starts a span, which is current until it is closed.
     *
     * @return The span.
     */
    public Span span() {
        return telemetry.span("work").start();
    }

    @Override
    public void close() {
        RunningTelemetry.install(before);
        telemetry.close();
    }
}
