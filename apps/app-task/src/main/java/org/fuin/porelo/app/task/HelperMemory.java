package org.fuin.porelo.app.task;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.HashSet;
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

    private static final Duration LIMIT = Duration.ofSeconds(5);

    /** The newest entries that are read; a journal can hold years of started units. */
    private static final int ENTRIES = 5000;

    /**
     * How long before its container a task's helpers may have started. Reading too far back does no
     * harm, since only a helper's newest start counts.
     */
    private static final Duration AHEAD = Duration.ofHours(1);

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
        if (missing.isEmpty()) {
            return Set.of();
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
                                            "--output-fields=MESSAGE,MESSAGE_ID,USER_INVOCATION_ID",
                                            "--lines=" + ENTRIES,
                                            "--since",
                                            "@" + start.getEpochSecond(),
                                            "MESSAGE_ID=" + STARTED,
                                            "+",
                                            "MESSAGE_ID=" + ENDED)
                                    .withTimeout(LIMIT));
        } catch (DateTimeParseException | CommandException ex) {
            return Set.of();
        }
        return result.successful() ? among(result.standardOutput(), container, missing) : Set.of();
    }

    /**
     * Finds the helpers whose newest start is one the kernel ended a process of.
     *
     * @param entries The journal's entries, one JSON object on each line, the oldest first.
     * @param container The task's container name.
     * @param missing The helpers' names.
     * @return Those of them.
     */
    static Set<String> among(
            final String entries, final String container, final Set<String> missing) {
        final Map<String, String> newest = new HashMap<>();
        final Set<String> ended = new HashSet<>();
        for (final String line : entries.lines().toList()) {
            final Map<?, ?> entry = entry(line);
            if (entry == null || !(entry.get("USER_INVOCATION_ID") instanceof String invocation)) {
                continue;
            }
            if (ENDED.equals(entry.get("MESSAGE_ID"))) {
                ended.add(invocation);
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
        final Set<String> found = new HashSet<>();
        for (final String helper : missing) {
            final String invocation = newest.get("porelo " + container + " " + helper + ".");
            if (invocation != null && ended.contains(invocation)) {
                found.add(helper);
            }
        }
        return found;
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
     * Returns what the status adds to a helper that is not running. The journal does not tell the
     * helper's own bound from the machine's, so neither is named as the one that was reached.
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
