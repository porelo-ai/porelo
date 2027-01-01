package org.fuin.porelo.app.task;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.model.AgentWaiting;
import org.fuin.porelo.app.model.TaskInventory;
import org.jspecify.annotations.Nullable;

/**
 * Reads a task back from the row the daemon sends for it, the reverse of {@link
 * TaskInventory.Task#asMap()}, so a view fed by {@code Watch} renders the same record the listing
 * does.
 *
 * <p>What a row carries as a nested report of its own - how the agent's run ended, the files handed
 * in, the builds of its pushes, the file it handed back - is not read back: no listing shows it,
 * and the task carries the value of one nothing is known about instead. An empty string the row
 * sends for an absent value is read back as absent, as {@code asMap} writes it.
 */
final class TaskRows {

    /** No instances. */
    private TaskRows() {}

    /**
     * Reads the tasks of one {@code Watch} or {@code List} answer.
     *
     * @param rows The rows, as sent.
     * @return The tasks, in the same order.
     */
    static List<TaskInventory.Task> read(final List<?> rows) {
        return rows.stream()
                .filter(Map.class::isInstance)
                .map(row -> read((Map<?, ?>) row))
                .toList();
    }

    /**
     * Reads one task.
     *
     * @param row The row, as sent.
     * @return The task.
     */
    static TaskInventory.Task read(final Map<?, ?> row) {
        final String within = text(row, "task");
        final TaskInventory.Task read = withoutReadableName(row, within);
        // The daemon sends what is shown; only what no command takes is a readable name.
        final String shown = text(row, "display");
        return shown.isEmpty() || shown.equals(read.commandName())
                ? read
                : read.toBuilder().readable(shown).build();
    }

    private static TaskInventory.Task withoutReadableName(
            final Map<?, ?> row, final String within) {
        return TaskInventory.Task.builder()
                .name(text(row, "name"))
                .project(absent(row, "project"))
                .securityClass(absent(row, "securityClass"))
                .state(text(row, "state"))
                .running(flag(row, "running"))
                .helpers(number(row, "helpers"))
                .agent(absent(row, "agent"))
                .mode(absent(row, "mode"))
                .prompt(absent(row, "prompt"))
                .branch(absent(row, "branch"))
                .since(text(row, "since"))
                .activity(
                        named(
                                TaskInventory.Activity.class,
                                text(row, "activity"),
                                TaskInventory.Activity.UNKNOWN))
                .waitingFor(absent(row, "waitingFor"))
                .clearance(absent(row, "clearance"))
                .label(absent(row, "label"))
                .waiting((int) number(row, "waiting"))
                .startAction(text(row, "startAction"))
                .startDetail(text(row, "startDetail"))
                .repository(absent(row, "repository"))
                .commit(absent(row, "commit"))
                .derived(
                        new AgentWaiting.Derived(
                                named(
                                        AgentWaiting.Screen.class,
                                        text(row, "screen"),
                                        AgentWaiting.Screen.UNSEEN),
                                text(row, "screenWaitingFor"),
                                flag(row, "screenUnproven"),
                                text(row, "lastMessage"),
                                named(
                                        AgentWaiting.Asked.class,
                                        text(row, "asked"),
                                        AgentWaiting.Asked.CANNOT_SAY),
                                text(row, "askedFrom"),
                                text(row, "session"),
                                flag(row, "sessionContinued"),
                                // The row carries its activity already worked out; the turn
                                // it came from is not on the wire.
                                AgentWaiting.Turn.CANNOT_SAY))
                .credentials(texts(row.get("credentials")))
                .grants(nested(row.get("grants")))
                .provider(absent(row, "provider"))
                .parameters(parameters(row.get("parameters")))
                .phase(text(row, "phase"))
                .lastWrote(text(row, "lastWrote"))
                .inboxWaiting((int) number(row, "inboxWaiting"))
                .forgeBranch(absent(row, "forgeBranch"))
                .certified(flag(row, "certified"))
                .certifiedUntil(text(row, "certifiedUntil"))
                .certificateMeantToEnd(flag(row, "certificateMeantToEnd"))
                .model(text(row, "model"))
                .modelLabel(text(row, "modelLabel"))
                .modelFrom(text(row, "modelFrom"))
                .named(absent(row, "named"))
                // The name within its project, as the sender worked it out: a client that cut it
                // from the container name would follow a rule that has changed before.
                .logicalTask(within)
                .ended(ended(row.get("ended")))
                // Read only on its one repository or on every one, as the daemon recorded it.
                .readOnly(
                        "readOnly".equals(row.get("workspace"))
                                || "allRepositories".equals(row.get("workspace")))
                .runtime(absent(row, "runtime"))
                .lacks(
                        row.get("lacks") instanceof List<?> lacks
                                ? lacks.stream().map(String::valueOf).toList()
                                : null)
                // Only the daemon's own word takes the mark away.
                .weaker(!Boolean.FALSE.equals(row.get("weaker")))
                // Absent where the start named none, and from an older daemon.
                .effort(absent(row, "effort"))
                .build();
    }

    private static TaskInventory.@Nullable Ended ended(final @Nullable Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return null;
        }
        final TaskInventory.EndOutcome outcome =
                known(TaskInventory.EndOutcome.class, text(map, "outcome"));
        return outcome == null
                ? null
                : new TaskInventory.Ended(outcome, text(map, "why"), text(map, "at"));
    }

    private static String text(final Map<?, ?> row, final String key) {
        final Object value = row.get(key);
        return value == null ? "" : String.valueOf(value);
    }

    private static @Nullable String absent(final Map<?, ?> row, final String key) {
        final String value = text(row, key);
        return value.isEmpty() ? null : value;
    }

    private static boolean flag(final Map<?, ?> row, final String key) {
        return Boolean.TRUE.equals(row.get(key));
    }

    private static long number(final Map<?, ?> row, final String key) {
        return row.get(key) instanceof Number number ? number.longValue() : 0;
    }

    private static Map<String, String> texts(final @Nullable Object value) {
        final Map<String, String> read = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            map.forEach((key, entry) -> read.put(String.valueOf(key), String.valueOf(entry)));
        }
        return read;
    }

    private static Map<String, TaskInventory.ParameterGiven> parameters(
            final @Nullable Object value) {
        final Map<String, TaskInventory.ParameterGiven> read = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            map.forEach(
                    (key, entry) -> {
                        if (entry instanceof Map<?, ?> fields
                                && fields.get("values") instanceof java.util.List<?> listed) {
                            read.put(
                                    String.valueOf(key),
                                    new TaskInventory.ParameterGiven(
                                            listed.stream().map(String::valueOf).toList(),
                                            String.valueOf(fields.get("origin"))));
                        }
                    });
        }
        return read;
    }

    private static Map<String, Map<String, String>> nested(final @Nullable Object value) {
        final Map<String, Map<String, String>> read = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            map.forEach((key, entry) -> read.put(String.valueOf(key), texts(entry)));
        }
        return read;
    }

    private static <E extends Enum<E>> E named(
            final Class<E> type, final String name, final E fallback) {
        final E known = known(type, name);
        // A later daemon may send a value this client does not know; it is shown as the one that
        // says nothing rather than refused.
        return known == null ? fallback : known;
    }

    private static <E extends Enum<E>> @Nullable E known(final Class<E> type, final String name) {
        try {
            return Enum.valueOf(type, name);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
