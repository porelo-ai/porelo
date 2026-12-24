package org.fuin.porelo.app.export;

import java.io.IOException;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.EventLog;
import org.jspecify.annotations.Nullable;

/**
 * What the event log holds for a destination behind a line.
 *
 * @param <T> What a line becomes.
 * @param chosen The lines it gets, oldest first.
 * @param end The last line read, chosen or not; the line read from when there is none behind it.
 * @param stopped Why no line behind {@code end} is read, or {@code null} at the log's end.
 */
record ExportReading<T>(List<ExportLine<T>> chosen, ExportMark end, @Nullable String stopped) {

    /**
     * Reads it.
     *
     * @param <T> What a line becomes.
     * @param log The event log.
     * @param destination The destination.
     * @param signal The signal.
     * @param done The line to read behind.
     * @return What is there.
     * @throws IOException The log cannot be read, or no longer holds that line as it was: reading
     *     on would send lines again or leave some out.
     */
    static <T> ExportReading<T> behind(
            final EventLog log,
            final ExportDestination destination,
            final ExportSignal<T> signal,
            final ExportMark done)
            throws IOException {
        List<Map<String, Object>> lines = log.after(Math.max(0, done.number() - 1));
        if (done.number() > 0) {
            if (lines.isEmpty() || !ExportLine.mark(lines.getFirst()).equals(done)) {
                throw new IOException(
                        "the event log no longer holds line "
                                + done.number()
                                + " as it was read; remove the destination and add it again to go"
                                + " on");
            }
            lines = lines.subList(1, lines.size());
        }
        final List<ExportLine<T>> chosen = new ArrayList<>();
        ExportMark end = done;
        for (final Map<String, Object> line : lines) {
            final ExportMark mark = ExportLine.mark(line);
            final ExportLine<T> found;
            try {
                if (mark.hash().isEmpty()) {
                    return new ExportReading<>(chosen, end, unreadable(mark));
                }
                found = ExportLine.of(line, destination, signal);
            } catch (final DateTimeParseException ex) {
                return new ExportReading<>(chosen, end, unreadable(mark));
            }
            if (found != null) {
                chosen.add(found);
            }
            end = mark;
        }
        return new ExportReading<>(chosen, end, null);
    }

    private static String unreadable(final ExportMark mark) {
        return "line "
                + mark.number()
                + " of the event log cannot be read; remove the destination and add it again, with"
                + " --from "
                + (mark.number() + 1)
                + " for what stands behind that line";
    }
}
