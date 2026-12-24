package org.fuin.porelo.app.export;

import java.time.Duration;
import java.util.List;
import org.fuin.porelo.app.cli.PoreloVersion;
import org.fuin.porelo.telemetry.RecordSender;
import org.fuin.porelo.telemetry.RecordSender.FinishedSpan;
import org.fuin.porelo.telemetry.RecordSender.LogRecord;
import org.fuin.porelo.telemetry.RecordSender.Total;
import org.fuin.porelo.telemetry.SendAnswer;

/** What takes a destination's batches, one signal each, and tells what became of them. */
interface ExportCollector {

    /** Sends log records. */
    SendAnswer logs(List<LogRecord> batch, Duration within);

    /** Sends spans. */
    SendAnswer spans(List<FinishedSpan> batch, Duration within);

    /** Sends totals. */
    SendAnswer totals(List<Total> batch, Duration within);

    /** The collector at a destination's address. */
    static ExportCollector of(final ExportDestination destination) {
        final RecordSender sender =
                new RecordSender(
                        destination.address(),
                        "porelod",
                        PoreloVersion.version(),
                        destination.id());
        return new ExportCollector() {
            @Override
            public SendAnswer logs(final List<LogRecord> batch, final Duration within) {
                return sender.logs(batch, within);
            }

            @Override
            public SendAnswer spans(final List<FinishedSpan> batch, final Duration within) {
                return sender.spans(batch, within);
            }

            @Override
            public SendAnswer totals(final List<Total> batch, final Duration within) {
                return sender.totals(batch, within);
            }
        };
    }
}
