package org.fuin.porelo.app.export;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.jspecify.annotations.Nullable;

/**
 * How far the export of task records is, read from its files and the event log without {@code
 * porelod}.
 */
public final class ExportStatus {

    private static final String SEE = "see 'porelo telemetry export status'";

    private ExportStatus() {}

    /**
     * One destination.
     *
     * @param destination It.
     * @param progress How far it is.
     * @param waiting The lines it has not got yet, oldest first.
     * @param stopped Why the log cannot be read on for it, or {@code null}.
     */
    record Row(
            ExportDestination destination,
            ExportProgress progress,
            List<ExportLine> waiting,
            @Nullable String stopped) {}

    /**
     * Returns every destination.
     *
     * @throws IOException The settings or the positions cannot be read.
     */
    static List<Row> rows(final PoreloContext context) throws IOException {
        final List<ExportDestination> destinations =
                ExportSettings.of(context.paths()).destinations();
        if (destinations.isEmpty()) {
            return List.of();
        }
        final Map<String, Map<String, ExportProgress>> positions =
                ExportPositions.of(context.paths()).read();
        final EventLog log = EventLog.of(context);
        final List<Row> rows = new ArrayList<>();
        for (final ExportDestination destination : destinations) {
            final ExportProgress progress = ExportPositions.of(positions, destination);
            try {
                final ExportReading reading =
                        ExportReading.behind(log, destination, progress.done());
                rows.add(new Row(destination, progress, reading.chosen(), reading.stopped()));
            } catch (final IOException ex) {
                rows.add(new Row(destination, progress, List.of(), ex.getMessage()));
            }
        }
        return rows;
    }

    /**
     * Says that lines of a task wait to be sent.
     *
     * @param context The account.
     * @param project The task's project, or {@code null} when it is not known.
     * @param container The task's container.
     * @return One line, or {@code null} when none waits.
     */
    public static @Nullable String ofTask(
            final PoreloContext context, final @Nullable String project, final String container) {
        final Map<Long, ExportLine> waiting = new TreeMap<>();
        try {
            for (final Row row : rows(context)) {
                if (row.stopped() != null
                        && project != null
                        && row.destination().projects().contains(project)) {
                    return "stopped; " + SEE;
                }
                row.waiting().stream()
                        .filter(line -> line.task().equals(container))
                        .forEach(line -> waiting.put(line.mark().number(), line));
            }
        } catch (final IOException ex) {
            return "cannot be read; " + SEE;
        }
        if (waiting.isEmpty()) {
            return null;
        }
        return waiting.size()
                + (waiting.size() == 1 ? " line waits" : " lines wait")
                + " to be sent since "
                + waiting.values().iterator().next().at()
                + "; "
                + SEE;
    }
}
