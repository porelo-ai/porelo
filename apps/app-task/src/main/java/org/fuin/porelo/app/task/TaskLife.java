package org.fuin.porelo.app.task;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.UsageSums;
import org.jspecify.annotations.Nullable;

/**
 * One change of a task's life: it keeps the task's open run in the task's work record, and collects
 * the lines the change writes to the account's event log.
 *
 * <p>A task has at most one open run. The first end closes it, whichever path it comes from; a
 * later one finds none open and writes no line. The record is changed under the work records' lock;
 * {@link #tell} writes the lines once the record is written and that lock released.
 *
 * <p>A line holds fixed words, numbers, the project, the task and the run, never a parameter, a
 * command line, a prompt or an output.
 */
final class TaskLife {

    /** Where a work record keeps it; no answer of a record holds it. */
    static final String MEMBER = "life";

    private static final String RUN = "run";

    /** When the open run began; there only while one is open. */
    private static final String BEGAN = "began";

    /** How the open run is being ended by a stop or a removal that has not yet ended it. */
    private static final String ENDING = "ending";

    /** The task's usage totals that earlier lines already told. */
    private static final String TOLD = "told";

    /** The task's stop is told, and no run began since. */
    private static final String STOPPED = "stopped";

    private static final String OUTCOME = "outcome";

    private static final List<String> TOKENS =
            List.of("input", "cacheRead", "cacheWrite", "output", "reasoning");

    private record Line(
            String kind, String project, String detail, String run, Map<String, Object> values) {}

    private final String container;

    private final List<Line> lines = new ArrayList<>();

    TaskLife(final String container) {
        this.container = container;
    }

    /** The task was made, and its first run begins. */
    void created(final Map<String, Object> record) {
        final Map<String, Object> life = new LinkedHashMap<>();
        open(life, String.valueOf(record.get("startedAt")));
        line(record, life, EventLog.TASK_CREATED, "task created", Map.of());
        line(record, life, EventLog.RUN_STARTED, "run started", Map.of());
        record.put(MEMBER, life);
    }

    /**
     * The task starts to work. A run that is open goes on, and a stop or a removal that never ended
     * it, killed half way, no longer says how it ends.
     */
    void runStarted(final Map<String, Object> record) {
        final Map<String, Object> life = of(record);
        if (life.get(BEGAN) != null) {
            if (life.remove(ENDING) != null) {
                record.put(MEMBER, life);
            }
            return;
        }
        open(life, Instant.now().toString());
        line(record, life, EventLog.RUN_STARTED, "run started", Map.of());
        record.put(MEMBER, life);
    }

    /**
     * A run ended by itself, or because a stop or a removal is ending it.
     *
     * @param outcome How it ended, unless a stop or a removal marked it.
     * @param exitCode Its agent's exit code, or {@code null} when there is none.
     * @param toolCalls How many tool calls it made, or {@code null} when that is not known.
     * @param endedAt When it ended, or {@code null} when that is not known.
     * @param usage The task's usage, whose totals the record holds.
     */
    void runEnded(
            final Map<String, Object> record,
            final String outcome,
            final @Nullable Integer exitCode,
            final @Nullable Integer toolCalls,
            final @Nullable Object endedAt,
            final UsageSums.Summary usage) {
        final Map<String, Object> life = of(record);
        if (life.get(BEGAN) == null) {
            return;
        }
        final String ended = life.get(ENDING) instanceof String marked ? marked : outcome;
        close(
                record,
                life,
                EventLog.RUN_ENDED,
                "run ended: " + ended,
                ended,
                exitCode,
                toolCalls,
                endedAt,
                usage);
    }

    /**
     * The task was stopped.
     *
     * @param before How the record said the task had ended before this stop, or {@code null}.
     * @param usage The task's usage, whose totals the record holds.
     */
    void stopped(
            final Map<String, Object> record,
            final @Nullable Object before,
            final UsageSums.Summary usage) {
        final Map<String, Object> life = of(record);
        // A record older than its life says a stop in its end alone.
        final boolean told =
                life.isEmpty()
                        ? TaskRunRecords.STOPPED.equals(before)
                        : Boolean.TRUE.equals(life.get(STOPPED));
        if (!told) {
            over(
                    record,
                    life,
                    EventLog.TASK_STOPPED,
                    "task stopped",
                    TaskRunRecords.STOPPED,
                    usage);
        }
        life.put(STOPPED, Boolean.TRUE);
        record.put(MEMBER, life);
    }

    /** The task was removed. */
    void removed(final Map<String, Object> record, final UsageSums.Summary usage) {
        over(
                record,
                of(record),
                EventLog.TASK_REMOVED,
                "task removed",
                TaskRunRecords.REMOVED,
                usage);
    }

    /**
     * Marks the open run as being ended, or takes the mark back.
     *
     * @param outcome The outcome whoever closes the run gives it, or {@code null} for none.
     * @return Whether the record changed; never when no run is open.
     */
    boolean ending(final Map<String, Object> record, final @Nullable String outcome) {
        final Map<String, Object> life = of(record);
        if (life.get(BEGAN) == null || java.util.Objects.equals(life.get(ENDING), outcome)) {
            return false;
        }
        if (outcome == null) {
            life.remove(ENDING);
        } else {
            life.put(ENDING, outcome);
        }
        record.put(MEMBER, life);
        return true;
    }

    /** Writes the lines; one that cannot be written is said and fails nothing. */
    void tell(final PoreloContext context) {
        for (final Line line : lines) {
            EventLog.record(
                    context,
                    line.kind(),
                    line.project(),
                    container,
                    line.detail(),
                    line.run(),
                    line.values());
        }
    }

    private static Map<String, Object> of(final Map<String, Object> record) {
        final Map<String, Object> life = new LinkedHashMap<>();
        if (record.get(MEMBER) instanceof Map<?, ?> kept) {
            kept.forEach((key, value) -> life.put(String.valueOf(key), value));
        }
        return life;
    }

    private static void open(final Map<String, Object> life, final String began) {
        // Never all zero, which a trace id must not be: a random UUID says its version.
        life.put(RUN, UUID.randomUUID().toString().replace("-", ""));
        life.put(BEGAN, began);
        life.remove(ENDING);
        life.remove(STOPPED);
    }

    private void line(
            final Map<String, Object> record,
            final Map<String, Object> life,
            final String kind,
            final String detail,
            final Map<String, Object> values) {
        lines.add(
                new Line(
                        kind,
                        record.get("project") instanceof String project ? project : "",
                        detail,
                        life.get(RUN) instanceof String run ? run : "",
                        values));
    }

    /** Tells the end of the task, which ends its open run where there is one. */
    private void over(
            final Map<String, Object> record,
            final Map<String, Object> life,
            final String kind,
            final String detail,
            final String outcome,
            final UsageSums.Summary usage) {
        if (life.get(BEGAN) == null) {
            line(record, life, kind, detail, Map.of());
        } else {
            // Unmarked, its container was down before: when the run really ended nobody saw.
            final Object endedAt = life.get(ENDING) == null ? null : record.get("endedAt");
            close(record, life, kind, detail, outcome, null, null, endedAt, usage);
        }
    }

    private void close(
            final Map<String, Object> record,
            final Map<String, Object> life,
            final String kind,
            final String detail,
            final String outcome,
            final @Nullable Integer exitCode,
            final @Nullable Integer toolCalls,
            final @Nullable Object endedAt,
            final UsageSums.Summary usage) {
        final String began = String.valueOf(life.remove(BEGAN));
        life.remove(ENDING);
        final Map<String, Object> ended = new LinkedHashMap<>();
        ended.put(BEGAN, began);
        ended.put(OUTCOME, outcome);
        if (exitCode != null) {
            ended.put("exitCode", Long.valueOf(exitCode));
        }
        line(record, life, kind, detail, ended);

        final Map<String, Object> numbers = new LinkedHashMap<>();
        numbers.put(OUTCOME, outcome);
        final Long lasted = endedAt == null ? null : lasted(began, endedAt);
        if (lasted != null) {
            numbers.put("durationMillis", lasted);
        }
        used(life, usage, numbers);
        if (toolCalls != null) {
            numbers.put("toolCalls", Long.valueOf(toolCalls));
        }
        line(record, life, EventLog.RUN_NUMBERS, "run numbers", numbers);
        record.put(MEMBER, life);
    }

    /** Puts what the task used since the lines before told it; what is not known is left out. */
    private static void used(
            final Map<String, Object> life,
            final UsageSums.Summary usage,
            final Map<String, Object> numbers) {
        if (!"available".equals(usage.state())) {
            return;
        }
        final Map<String, Object> totals = usage.totals().asMap();
        final Object told = life.get(TOLD);
        final long requests = number(totals, "requests") - number(told, "requests");
        if (requests >= 0) {
            numbers.put("requests", Long.valueOf(requests));
        }
        for (final String kind : TOKENS) {
            final Object now = totals.get(kind);
            if (!(now instanceof Map<?, ?> count) || count.get("tokens") == null) {
                continue;
            }
            final Object before = told instanceof Map<?, ?> earlier ? earlier.get(kind) : null;
            final long tokens = number(now, "tokens") - number(before, "tokens");
            final boolean unreported = number(now, "missing") > number(before, "missing");
            // Nothing new, while a request of this run left the kind out: not known, never 0.
            if (tokens > 0 || tokens == 0 && !unreported) {
                numbers.put(kind, Long.valueOf(tokens));
            }
        }
        life.put(TOLD, totals);
    }

    private static long number(final @Nullable Object counts, final String name) {
        return counts instanceof Map<?, ?> map && map.get(name) instanceof Number number
                ? number.longValue()
                : 0;
    }

    private static @Nullable Long lasted(final String began, final Object ended) {
        try {
            final long millis =
                    Duration.between(Instant.parse(began), Instant.parse(String.valueOf(ended)))
                            .toMillis();
            // The clock was set back meanwhile: how long it took is not known.
            return millis < 0 ? null : Long.valueOf(millis);
        } catch (DateTimeParseException ex) {
            return null;
        }
    }
}
