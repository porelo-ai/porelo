package org.fuin.porelo.app.export;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.telemetry.SendAnswer;
import org.jspecify.annotations.Nullable;

/**
 * One of the forms in which lines of the event log leave: log records, spans or metrics. Each has a
 * position of its own at each destination.
 *
 * @param <T> What a line becomes.
 */
interface ExportSignal<T> {

    /** Every signal, in the order they are sent and shown. */
    List<ExportSignal<?>> ALL = List.of(new LogSignal(), new SpanSignal(), new MetricSignal());

    /** Its name in the positions' file and in the status. */
    String word();

    /** Whether a destination gets it, which its kinds alone decide. */
    boolean goesTo(ExportDestination destination);

    /**
     * Returns what a line becomes.
     *
     * @param line The line, of a kind and a project the destination gets.
     * @param at When it was written.
     * @return It, or {@code null} when the line is nothing in this signal.
     */
    @Nullable T of(Map<String, Object> line, Instant at);

    /**
     * Sends a batch.
     *
     * @param collector What takes it.
     * @param destination Whose collector that is.
     * @param before How far the destination is without the batch.
     * @param batch The batch.
     * @param within The longest it may take.
     * @return What became of it.
     */
    SendAnswer send(
            ExportCollector collector,
            ExportDestination destination,
            ExportProgress before,
            List<T> batch,
            Duration within);

    /** How far a destination is once a batch was taken, apart from its position. */
    default ExportProgress with(final ExportProgress before, final List<T> batch) {
        return before;
    }

    /**
     * Whether each send holds all there is, so that a later one makes up for one that was refused
     * and no line is ever passed over.
     */
    default boolean whole() {
        return false;
    }
}
