package org.fuin.porelo.app.export;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.telemetry.SendAnswer;
import org.jspecify.annotations.Nullable;

/**
 * The numbers of ended runs as running totals. Each send holds the whole totals since the
 * destination was added, so one that arrives twice counts once and the newest makes up for all
 * before it.
 */
final class MetricSignal implements ExportSignal<ExportTotals> {

    @Override
    public String word() {
        return ExportPositions.METRICS;
    }

    @Override
    public boolean goesTo(final ExportDestination destination) {
        return destination.kinds().contains(ExportKind.NUMBERS);
    }

    @Override
    public @Nullable ExportTotals of(final Map<String, Object> line, final Instant at) {
        return EventLog.RUN_NUMBERS.equals(ExportLine.word(line, "kind"))
                ? ExportTotals.of(ExportLine.word(line, "project"), ExportLine.values(line))
                : null;
    }

    @Override
    public SendAnswer send(
            final ExportCollector collector,
            final ExportDestination destination,
            final ExportProgress before,
            final List<ExportTotals> batch,
            final Duration within) {
        return collector.totals(with(before, batch).totals().since(destination.added()), within);
    }

    @Override
    public ExportProgress with(final ExportProgress before, final List<ExportTotals> batch) {
        ExportTotals all = before.totals();
        for (final ExportTotals each : batch) {
            all = all.plus(each);
        }
        return before.totals(all);
    }

    @Override
    public boolean whole() {
        return true;
    }
}
