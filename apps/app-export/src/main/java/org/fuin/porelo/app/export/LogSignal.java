package org.fuin.porelo.app.export;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.telemetry.RecordSender.LogRecord;
import org.fuin.porelo.telemetry.SendAnswer;

/**
 * Every chosen line as a log record.
 *
 * <p>The record holds the closed list built here and nothing else of the line: never its free text.
 */
final class LogSignal implements ExportSignal<LogRecord> {

    @Override
    public String word() {
        return ExportPositions.LOGS;
    }

    @Override
    public boolean goesTo(final ExportDestination destination) {
        return true;
    }

    @Override
    public LogRecord of(final Map<String, Object> line, final Instant at) {
        final String kind = ExportLine.word(line, "kind");
        final Map<String, Object> attributes = new HashMap<>(ExportLine.about(line));
        attributes.put("porelo.record.kind", kind);
        final Map<?, ?> values = ExportLine.values(line);
        put(attributes, "porelo.run.requests", ExportLine.number(values, "requests"));
        put(attributes, "porelo.run.tool_calls", ExportLine.number(values, "toolCalls"));
        put(attributes, "gen_ai.usage.input_tokens", ExportLine.inputTokens(values));
        put(attributes, "gen_ai.usage.output_tokens", ExportLine.number(values, "output"));
        final Long millis = ExportLine.number(values, "durationMillis");
        put(attributes, "porelo.run.duration_seconds", millis == null ? null : millis / 1000);
        return new LogRecord(at, kind, ExportLine.run(line), attributes);
    }

    @Override
    public SendAnswer send(
            final ExportCollector collector,
            final ExportDestination destination,
            final ExportProgress before,
            final List<LogRecord> batch,
            final Duration within) {
        return collector.logs(batch, within);
    }

    private static void put(
            final Map<String, Object> attributes,
            final String key,
            final @org.jspecify.annotations.Nullable Long value) {
        if (value != null) {
            attributes.put(key, value);
        }
    }
}
