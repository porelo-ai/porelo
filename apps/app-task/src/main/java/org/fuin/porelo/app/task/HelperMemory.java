package org.fuin.porelo.app.task;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.jspecify.annotations.Nullable;

/**
 * Says whether the kernel ended a process of a task's helper for memory. A helper's scope is gone
 * with its last process, and its counts with it; what systemd wrote into the account's journal is
 * all that is left.
 */
final class HelperMemory {

    /** systemd's own id of the entry "Started a unit", the same on every machine. */
    static final String STARTED = "39f53479d3a045ac8e11786248231fbf";

    /** systemd's own id of the entry "The kernel ended processes of a unit for memory". */
    static final String ENDED = "fe6faa94e7774663a0da52717891d8ef";

    /** systemd's own id of the entry on what a unit took, written as the unit ends. */
    static final String TOOK = "ae8f7b866b0347b9af31fe1c80b127c0";

    private static final Duration LIMIT = Duration.ofSeconds(5);

    /** The newest entries that are read; a journal can hold years of started units. */
    private static final int ENTRIES = 10000;

    /**
     * How long before its container a task's helpers may have started. Reading too far back does no
     * harm, since only a helper's newest start counts.
     */
    private static final Duration AHEAD = Duration.ofHours(1);

    /**
     * What the journal says of a helper the kernel ended a process of for memory.
     *
     * @param at When the kernel last did, or {@code null} when the entry does not say.
     * @param peak The most memory the helper took, in bytes, or {@code null} when systemd left no
     *     entry on it.
     * @param ended When the helper itself ended, or {@code null} when systemd left no entry on it.
     */
    record End(@Nullable Instant at, @Nullable Long peak, @Nullable Instant ended) {}

    private HelperMemory() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Asks the journal once about all helpers of a task that are not running.
     *
     * @param runner Asks the journal.
     * @param container The task's container name.
     * @param since When the task started, ISO-8601.
     * @param missing The helpers' names.
     * @return Those of them the kernel ended a process of for memory; none when nothing can be
     *     said.
     */
    static Set<String> ended(
            final CommandRunner runner,
            final String container,
            final String since,
            final Set<String> missing) {
        final Map<String, End> ends = ends(runner, container, since, missing);
        return ends == null ? Set.of() : ends.keySet();
    }

    /**
     * Asks the journal once about all helpers of a task that are not running.
     *
     * @param runner Asks the journal.
     * @param container The task's container name.
     * @param since When the task started, ISO-8601.
     * @param missing The helpers' names.
     * @return What it says of each the kernel ended a process of for memory, or {@code null} when
     *     it did not answer.
     */
    static @Nullable Map<String, End> ends(
            final CommandRunner runner,
            final String container,
            final String since,
            final Set<String> missing) {
        if (missing.isEmpty()) {
            return Map.of();
        }
        final CommandResult result;
        try {
            final Instant start = OffsetDateTime.parse(since).toInstant().minus(AHEAD);
            result =
                    runner.run(
                            Command.of(
                                            "journalctl",
                                            "--user",
                                            "-q",
                                            "--no-pager",
                                            "-o",
                                            "json",
                                            "--output-fields=MESSAGE,MESSAGE_ID,USER_INVOCATION_ID,"
                                                    + "MEMORY_PEAK",
                                            "--lines=" + ENTRIES,
                                            "--since",
                                            "@" + start.getEpochSecond(),
                                            "MESSAGE_ID=" + STARTED,
                                            "+",
                                            "MESSAGE_ID=" + ENDED,
                                            "+",
                                            "MESSAGE_ID=" + TOOK)
                                    .withTimeout(LIMIT));
        } catch (DateTimeParseException | CommandException ex) {
            return null;
        }
        return result.successful() ? among(result.standardOutput(), container, missing) : null;
    }

    /**
     * Finds the helpers whose newest start is one the kernel ended a process of.
     *
     * @param entries The journal's entries, one JSON object on each line, the oldest first.
     * @param container The task's container name.
     * @param missing The helpers' names.
     * @return What the journal says of each of them.
     */
    static Map<String, End> among(
            final String entries, final String container, final Set<String> missing) {
        final Map<String, String> newest = new HashMap<>();
        final Map<String, End> ended = new HashMap<>();
        final Map<String, End> took = new HashMap<>();
        for (final String line : entries.lines().toList()) {
            final Map<?, ?> entry = entry(line);
            if (entry == null || !(entry.get("USER_INVOCATION_ID") instanceof String invocation)) {
                continue;
            }
            if (ENDED.equals(entry.get("MESSAGE_ID"))) {
                ended.put(invocation, new End(moment(entry), null, null));
            } else if (TOOK.equals(entry.get("MESSAGE_ID"))) {
                took.put(
                        invocation, new End(null, number(entry.get("MEMORY_PEAK")), moment(entry)));
            } else if (STARTED.equals(entry.get("MESSAGE_ID"))
                    && entry.get("MESSAGE") instanceof String message) {
                // "Started <unit> - <description>.": the whole description is compared, since one
                // task's name may begin another's.
                final int dash = message.indexOf(" - ");
                if (dash >= 0) {
                    newest.put(message.substring(dash + 3), invocation);
                }
            }
        }
        final Map<String, End> found = new HashMap<>();
        for (final String helper : missing) {
            final String invocation = newest.get("porelo " + container + " " + helper + ".");
            final End end = invocation == null ? null : ended.get(invocation);
            if (end != null) {
                final End last = took.get(invocation);
                found.put(
                        helper,
                        new End(
                                end.at(),
                                last == null ? null : last.peak(),
                                last == null ? null : last.ended()));
            }
        }
        return found;
    }

    /** When an entry was written, which the journal gives in microseconds. */
    private static @Nullable Instant moment(final Map<?, ?> entry) {
        final Long micros = number(entry.get("__REALTIME_TIMESTAMP"));
        return micros == null ? null : Instant.EPOCH.plus(micros, ChronoUnit.MICROS);
    }

    private static @Nullable Long number(final @Nullable Object value) {
        try {
            return value instanceof String text ? Long.valueOf(text) : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static @Nullable Map<?, ?> entry(final String line) {
        try {
            return Json.parse(line) instanceof Map<?, ?> entry ? entry : null;
        } catch (RuntimeException ex) {
            // A line that is not one entry says nothing.
            return null;
        }
    }

    /**
     * Returns what the status adds to a helper that is not running and of which porelod has learned
     * nothing: no bound is named as the one that was reached.
     *
     * @param limits The unit properties the helper was started with.
     * @return The words.
     */
    static String said(final List<String> limits) {
        final String bound = "MemoryMax=";
        return "; the kernel ended a process of this helper because memory ran out"
                + limits.stream()
                        .filter(limit -> limit.startsWith(bound))
                        .map(limit -> " (it may use " + limit.substring(bound.length()) + ")")
                        .findFirst()
                        .orElse("");
    }
}
