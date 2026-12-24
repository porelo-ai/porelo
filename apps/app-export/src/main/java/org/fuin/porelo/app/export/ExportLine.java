package org.fuin.porelo.app.export;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.fuin.porelo.telemetry.RecordSender.LogRecord;
import org.jspecify.annotations.Nullable;

/**
 * A line of the event log that a destination gets, as the log record it becomes.
 *
 * <p>The record holds the closed list built here and nothing else of the line: never its free text.
 * The token names are those of version 0.1.0 of the OpenTelemetry conventions for generative AI,
 * where the input counts what was read from and written to a cache, and the output the reasoning.
 *
 * @param mark The line.
 * @param at When it was written.
 * @param task The task it is about.
 * @param record What is sent of it.
 */
record ExportLine(ExportMark mark, Instant at, String task, LogRecord record) {

    /** A run's id, which is also its trace: hex digits, not all zero. */
    private static final Pattern RUN = Pattern.compile("(?!0{32})[0-9a-f]{32}");

    private static final Set<String> OUTCOMES = Set.of("done", "failed", "stopped", "removed");

    /**
     * Returns what a destination gets of a line.
     *
     * @param line The line, as the event log reads it.
     * @param destination The destination.
     * @return It, or {@code null} when the line is not chosen.
     * @throws DateTimeParseException A chosen line's time does not read.
     */
    static @Nullable ExportLine of(
            final Map<String, Object> line, final ExportDestination destination) {
        final String kind = word(line, "kind");
        final String project = word(line, "project");
        if (!destination.projects().contains(project)
                || destination.kinds().stream().noneMatch(each -> each.holds(kind))) {
            return null;
        }
        final Instant at = Instant.parse(word(line, "at"));
        final ExportMark mark = mark(line);
        final String task = word(line, "task");
        final Map<String, Object> attributes = new HashMap<>();
        attributes.put("porelo.record.kind", kind);
        attributes.put("porelo.record.sequence", mark.number());
        attributes.put("porelo.project", project);
        attributes.put("porelo.task.id", task);
        final String run = RUN.matcher(word(line, "run")).matches() ? word(line, "run") : null;
        if (run != null) {
            attributes.put("porelo.run.id", run);
        }
        if (line.get("values") instanceof Map<?, ?> values) {
            values(values, attributes);
        }
        return new ExportLine(mark, at, task, new LogRecord(at, kind, run, attributes));
    }

    /** The line's place in the log. */
    static ExportMark mark(final Map<String, Object> line) {
        return new ExportMark(
                line.get("number") instanceof Long number ? number : 0, word(line, "hash"));
    }

    private static void values(final Map<?, ?> values, final Map<String, Object> attributes) {
        if (values.get("outcome") instanceof String outcome && OUTCOMES.contains(outcome)) {
            attributes.put("porelo.run.outcome", outcome);
        }
        if (values.get("exitCode") instanceof Long code) {
            attributes.put("process.exit.code", code);
        }
        if (values.get("durationMillis") instanceof Long millis) {
            attributes.put("porelo.run.duration_seconds", millis / 1000);
        }
        number(values, "requests", "porelo.run.requests", attributes);
        number(values, "toolCalls", "porelo.run.tool_calls", attributes);
        number(values, "output", "gen_ai.usage.output_tokens", attributes);
        if (values.get("input") instanceof Long input) {
            // Porelo counts them apart; a kind the provider does not report is not there to add.
            long all = input;
            for (final String cached : List.of("cacheRead", "cacheWrite")) {
                all += values.get(cached) instanceof Long tokens ? tokens : 0;
            }
            attributes.put("gen_ai.usage.input_tokens", all);
        }
    }

    private static void number(
            final Map<?, ?> values,
            final String name,
            final String key,
            final Map<String, Object> attributes) {
        if (values.get(name) instanceof Long number) {
            attributes.put(key, number);
        }
    }

    private static String word(final Map<String, Object> line, final String member) {
        return line.get(member) instanceof String word ? word : "";
    }
}
