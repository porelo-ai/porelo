package org.fuin.porelo.app.export;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.fuin.porelo.telemetry.RecordSender.Total;

/**
 * What ended runs used together, for each project and outcome. A number no run's line held is not
 * there, never 0.
 *
 * @param sums The numbers by the project and the outcome they belong to.
 */
record ExportTotals(Map<Of, Map<Number, Long>> sums) {

    /** Nothing counted yet. */
    static final ExportTotals NONE = new ExportTotals(Map.of());

    /**
     * What a number is counted for; a task or a run would make a series of its own for ever.
     *
     * @param project The project.
     * @param outcome How the runs ended, empty when their lines do not say it.
     */
    record Of(String project, String outcome) {}

    /** What is counted. */
    enum Number {
        RUNS("runs", "porelo.task.runs", "{run}", ""),
        // Whole seconds of each run would lose up to one for each.
        MILLIS("durationMillis", "porelo.task.run.time", "s", ""),
        REQUESTS("requests", "porelo.task.requests", "{request}", ""),
        TOOL_CALLS("toolCalls", "porelo.task.tool_calls", "{call}", ""),
        INPUT("input", "porelo.task.tokens", "{token}", "input"),
        OUTPUT("output", "porelo.task.tokens", "{token}", "output");

        private final String member;

        private final String metric;

        private final String unit;

        private final String type;

        Number(final String member, final String metric, final String unit, final String type) {
            this.member = member;
            this.metric = metric;
            this.unit = unit;
            this.type = type;
        }
    }

    /** Keeps the numbers as they are. */
    ExportTotals {
        final Map<Of, Map<Number, Long>> kept = new LinkedHashMap<>();
        sums.forEach((of, numbers) -> kept.put(of, Map.copyOf(numbers)));
        sums = Map.copyOf(kept);
    }

    /**
     * What one run used.
     *
     * @param project The run's project.
     * @param values The values of its numbers' line; a number below zero is none.
     */
    static ExportTotals of(final String project, final Map<?, ?> values) {
        final Map<Number, Long> numbers = new EnumMap<>(Number.class);
        for (final Number number : Number.values()) {
            final Long value =
                    switch (number) {
                        case RUNS -> Long.valueOf(1);
                        case INPUT -> ExportLine.inputTokens(values);
                        default -> ExportLine.number(values, number.member);
                    };
            if (value != null && value >= 0) {
                numbers.put(number, value);
            }
        }
        final String outcome = ExportLine.outcome(values);
        return new ExportTotals(Map.of(new Of(project, outcome == null ? "" : outcome), numbers));
    }

    /** These and others together. */
    ExportTotals plus(final ExportTotals more) {
        final Map<Of, Map<Number, Long>> all = new LinkedHashMap<>(sums);
        more.sums.forEach(
                (of, numbers) -> {
                    final Map<Number, Long> together =
                            new LinkedHashMap<>(all.getOrDefault(of, Map.of()));
                    numbers.forEach(
                            (number, value) -> together.merge(number, value, Math::addExact));
                    all.put(of, together);
                });
        return new ExportTotals(all);
    }

    /** The metrics that carry them, with a closed list of attributes. */
    List<Total> since(final Instant start) {
        final List<Total> totals = new ArrayList<>();
        sums.forEach(
                (of, numbers) ->
                        numbers.forEach(
                                (number, value) -> {
                                    final Map<String, String> attributes = new TreeMap<>();
                                    attributes.put("porelo.project", of.project());
                                    if (!of.outcome().isEmpty()) {
                                        attributes.put("porelo.run.outcome", of.outcome());
                                    }
                                    if (!number.type.isEmpty()) {
                                        attributes.put("gen_ai.token.type", number.type);
                                    }
                                    totals.add(
                                            new Total(
                                                    number.metric,
                                                    number.unit,
                                                    number == Number.MILLIS ? value / 1000 : value,
                                                    start,
                                                    attributes));
                                }));
        return totals;
    }

    /** As the positions' file holds them. */
    List<Map<String, Object>> written() {
        final List<Map<String, Object>> written = new ArrayList<>();
        sums.forEach(
                (of, numbers) -> {
                    final Map<String, Object> each = new LinkedHashMap<>();
                    each.put("project", of.project());
                    each.put("outcome", of.outcome());
                    numbers.forEach((number, value) -> each.put(number.member, value));
                    written.add(each);
                });
        return written;
    }

    /** What {@link #written} gave. */
    static ExportTotals read(final List<?> written) {
        final Map<Of, Map<Number, Long>> sums = new LinkedHashMap<>();
        for (final Object each : written) {
            final Map<?, ?> kept = (Map<?, ?>) each;
            final Map<Number, Long> numbers = new EnumMap<>(Number.class);
            for (final Number number : Number.values()) {
                if (kept.get(number.member) != null) {
                    numbers.put(number, ExportFile.number(kept, number.member));
                }
            }
            sums.put(
                    new Of(ExportFile.text(kept, "project"), ExportFile.text(kept, "outcome")),
                    numbers);
        }
        return new ExportTotals(sums);
    }
}
