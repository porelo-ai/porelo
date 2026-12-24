package org.fuin.porelo.app.export;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * A line of the event log that a destination gets, as what it becomes in one signal.
 *
 * <p>What the signals take of a line is read here, with the checks of its form: never its free
 * text. The token names are those of version 0.1.0 of the OpenTelemetry conventions for generative
 * AI, where the input counts what was read from and written to a cache, and the output the
 * reasoning.
 *
 * @param <T> What it becomes.
 * @param mark The line.
 * @param at When it was written.
 * @param task The task it is about.
 * @param record What is sent of it.
 */
record ExportLine<T>(ExportMark mark, Instant at, String task, T record) {

    /** A run's id, which is also its trace: hex digits, not all zero. */
    private static final Pattern RUN = Pattern.compile("(?!0{32})[0-9a-f]{32}");

    private static final Set<String> OUTCOMES = Set.of("done", "failed", "stopped", "removed");

    /**
     * Returns what a destination gets of a line.
     *
     * @param <T> What the line becomes.
     * @param line The line, as the event log reads it.
     * @param destination The destination.
     * @param signal The signal.
     * @return It, or {@code null} when the line is not chosen or nothing in the signal.
     * @throws DateTimeParseException A chosen line's time does not read.
     */
    static <T> @Nullable ExportLine<T> of(
            final Map<String, Object> line,
            final ExportDestination destination,
            final ExportSignal<T> signal) {
        final String kind = word(line, "kind");
        if (!destination.projects().contains(word(line, "project"))
                || destination.kinds().stream().noneMatch(each -> each.holds(kind))) {
            return null;
        }
        final Instant at = Instant.parse(word(line, "at"));
        final T record = signal.of(line, at);
        return record == null ? null : new ExportLine<>(mark(line), at, word(line, "task"), record);
    }

    /** The line's place in the log. */
    static ExportMark mark(final Map<String, Object> line) {
        return new ExportMark(
                line.get("number") instanceof Long number ? number : 0, word(line, "hash"));
    }

    /** What a log record and a span both say of a line: what it is about and how a run ended. */
    static Map<String, Object> about(final Map<String, Object> line) {
        final Map<String, Object> attributes = new HashMap<>();
        attributes.put("porelo.record.sequence", mark(line).number());
        attributes.put("porelo.project", word(line, "project"));
        attributes.put("porelo.task.id", word(line, "task"));
        final String run = run(line);
        if (run != null) {
            attributes.put("porelo.run.id", run);
        }
        final Map<?, ?> values = values(line);
        final String outcome = outcome(values);
        if (outcome != null) {
            attributes.put("porelo.run.outcome", outcome);
        }
        if (values.get("exitCode") instanceof Long code) {
            attributes.put("process.exit.code", code);
        }
        return attributes;
    }

    /** The run's id, or {@code null} when there is none of its form. */
    static @Nullable String run(final Map<String, Object> line) {
        final String run = word(line, "run");
        return RUN.matcher(run).matches() ? run : null;
    }

    /** The line's values, empty for none. */
    static Map<?, ?> values(final Map<String, Object> line) {
        return line.get("values") instanceof Map<?, ?> values ? values : Map.of();
    }

    /** How the run ended, or {@code null} when the values hold no outcome Porelo knows. */
    static @Nullable String outcome(final Map<?, ?> values) {
        return values.get("outcome") instanceof String outcome && OUTCOMES.contains(outcome)
                ? outcome
                : null;
    }

    /** A whole number of the values, or {@code null} when it is not known. */
    static @Nullable Long number(final Map<?, ?> values, final String member) {
        return values.get(member) instanceof Long number ? number : null;
    }

    /** The input with what was read from and written to a cache, as far as those are known. */
    static @Nullable Long inputTokens(final Map<?, ?> values) {
        final Long input = number(values, "input");
        if (input == null) {
            return null;
        }
        // Porelo counts them apart; a kind the provider does not report is not there to add.
        long all = input;
        for (final String member : List.of("cacheRead", "cacheWrite")) {
            final Long cached = number(values, member);
            all += cached == null ? 0 : cached;
        }
        return all;
    }

    /** A time, or {@code null} for what is none. */
    static @Nullable Instant instant(final String text) {
        try {
            return Instant.parse(text);
        } catch (final DateTimeParseException ex) {
            return null;
        }
    }

    /** A word of a line, empty when it is not there. */
    static String word(final Map<String, Object> line, final String member) {
        return line.get(member) instanceof String word ? word : "";
    }
}
