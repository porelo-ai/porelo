package org.fuin.porelo.app.gate;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.TaskProtection;
import org.fuin.porelo.gate.GitGate;
import org.jspecify.annotations.Nullable;

/**
 * Reads back what a task's gate decided when a push arrived, so a review shows it before an
 * approval: {@code accepted} for a push judged by the task's certificate, {@code accepted,
 * unsigned} for one nothing could judge.
 */
public final class ArrivalVerdicts {

    private static final String ARRIVED = " arrived ";

    /** The value that names the task's runtime. */
    static final String RUNTIME = "runtime";

    /** The value that names the protections the task did not have. */
    static final String LACKS = "lacks";

    private ArrivalVerdicts() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the verdict the account's event log holds for a waiting push.
     *
     * @param context The machine.
     * @param project The project.
     * @param task The task, as its incoming ref names it.
     * @param commit The commit waiting at the gate.
     * @return The verdict, or {@code null} when the log records no arrival of that commit or cannot
     *     be read.
     */
    public static @Nullable String of(
            final PoreloContext context,
            final String project,
            final String task,
            final String commit) {
        try {
            return of(EventLog.of(context).entries(null), project, task, commit);
        } catch (final IOException | RuntimeException ex) {
            // Absent, never guessed: a review without the line is a review without its verdict.
            return null;
        }
    }

    /**
     * Returns the verdict of the newest arrival of a commit among event log lines.
     *
     * @param lines The event log's lines, oldest first.
     * @param project The project.
     * @param task The task, as its incoming ref names it.
     * @param commit The commit waiting at the gate.
     * @return The verdict, or {@code null} when no line records that commit's arrival.
     */
    static @Nullable String of(
            final List<Map<String, Object>> lines,
            final String project,
            final String task,
            final String commit) {
        final Map<String, Object> line = newest(lines, project, task, commit);
        if (line == null) {
            return null;
        }
        final String detail = String.valueOf(line.get("detail"));
        return detail.substring(detail.indexOf(": ", detail.indexOf(ARRIVED)) + 2);
    }

    /**
     * Returns how the task was held whose push brought a waiting commit, as its arrival recorded
     * it: what a later task of the same name is held like changes nothing of it.
     *
     * @param context The machine.
     * @param project The project.
     * @param push The push's name at the gate.
     * @param commit The commit waiting there.
     * @return What was recorded; {@link TaskProtection#UNKNOWN} without an arrival of that commit
     *     or a log that can be read.
     */
    public static TaskProtection protection(
            final PoreloContext context,
            final String project,
            final String push,
            final String commit) {
        try {
            return protection(EventLog.of(context).entries(null), project, push, commit);
        } catch (final IOException | RuntimeException ex) {
            return TaskProtection.UNKNOWN;
        }
    }

    static TaskProtection protection(
            final List<Map<String, Object>> lines,
            final String project,
            final String push,
            final String commit) {
        Map<String, Object> line = newest(lines, project, push, commit);
        if (line == null && push.endsWith(GitGate.RESCUED)) {
            // A task's rescued work arrives at the gate served for the task, under its own name.
            final String task = push.substring(0, push.length() - GitGate.RESCUED.length());
            line = newest(lines, project, task, commit);
        }
        if (line == null || !(line.get("values") instanceof Map<?, ?> values)) {
            return TaskProtection.UNKNOWN;
        }
        return TaskProtection.of(
                values.get(RUNTIME) instanceof String runtime ? runtime : null,
                values.get(LACKS) instanceof String lacks
                        ? lacks.isEmpty() ? List.of() : List.of(lacks.split(" "))
                        : null);
    }

    /** The newest line that records a commit's arrival, or null. */
    private static @Nullable Map<String, Object> newest(
            final List<Map<String, Object>> lines,
            final String project,
            final String task,
            final String commit) {
        Map<String, Object> newest = null;
        for (final Map<String, Object> line : lines) {
            if (!EventLog.ARRIVED.equals(line.get("kind"))
                    || !project.equals(line.get("project"))
                    || !task.equals(line.get("task"))
                    || !(line.get("detail") instanceof String detail)) {
                continue;
            }
            // "<old>..<new> arrived <instant>: <verdict>", as ArrivalRecords writes it.
            final int arrived = detail.indexOf(ARRIVED);
            final int range = detail.indexOf("..");
            final int colon = arrived < 0 ? -1 : detail.indexOf(": ", arrived);
            if (range < 0 || arrived < range || colon < 0) {
                continue;
            }
            if (detail.substring(range + 2, arrived).equals(commit)) {
                newest = line;
            }
        }
        return newest;
    }
}
