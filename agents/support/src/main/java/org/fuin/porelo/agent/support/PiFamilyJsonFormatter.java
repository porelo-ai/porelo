package org.fuin.porelo.agent.support;

import static org.fuin.porelo.agent.support.LogText.cut;
import static org.fuin.porelo.agent.support.LogText.firstLine;
import static org.fuin.porelo.agent.support.LogText.oneLine;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.agent.api.AgentEnd;
import org.fuin.porelo.agent.api.LogFormatter;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * Renders the JSON event stream of an agent of Pi's family ({@code --print --mode json}) as
 * readable lines, and reads from it how a run ended.
 *
 * <p>Most of what such an agent writes is streaming: every token arrives as a {@code
 * message_update} and every chunk of tool output as a {@code tool_execution_update}, and a single
 * line can hold a whole file. The finished message is repeated in {@code message_end}, so the
 * deltas are dropped and the assistant's text is taken from there.
 *
 * <p>An event of a type this formatter does not know is shown only when it reports an error or a
 * warning: nothing that went wrong is hidden. A line that is not a JSON object shows as it came,
 * cut. Where members of the family differ, the difference is configuration: an agent names the
 * events of its own that carry nothing a person reads.
 */
public final class PiFamilyJsonFormatter implements LogFormatter {

    /**
     * The lifecycle and streaming events every member writes: what they carry arrives again,
     * complete, in a later event.
     */
    public static final Set<String> SILENT_EVENTS =
            Set.of(
                    "session",
                    "agent_start",
                    "agent_settled",
                    "turn_start",
                    "turn_end",
                    "message_start",
                    "message_update",
                    "tool_execution_update");

    /** Prefixes a line the formatter recognised but could not read, so it is visibly not prose. */
    private static final String UNREADABLE = "[unreadable] ";

    /**
     * An HTTP status a provider's refusal starts its message with: {@code 401: ...}, {@code 403 Key
     * ...}.
     */
    private static final java.util.regex.Pattern LEADING_STATUS =
            java.util.regex.Pattern.compile("^([45]\\d{2})\\b");

    private final Set<String> silent;

    /** Creates a formatter that drops the {@link #SILENT_EVENTS} only. */
    public PiFamilyJsonFormatter() {
        this(Set.of());
    }

    /**
     * Creates a formatter that drops the {@link #SILENT_EVENTS} and the agent's own events given.
     *
     * @param alsoSilent The event types of the agent's own that carry nothing a person reads.
     */
    public PiFamilyJsonFormatter(final Collection<String> alsoSilent) {
        final Set<String> all = new HashSet<>(SILENT_EVENTS);
        all.addAll(alsoSilent);
        this.silent = Set.copyOf(all);
    }

    /**
     * Returns the event types this formatter drops.
     *
     * @return The event types.
     */
    public Set<String> silentEvents() {
        return silent;
    }

    /** {@inheritDoc} */
    @Override
    public @Nullable String format(String line) {
        final String shown = shape(line);
        return shown == null ? null : printableLine(shown);
    }

    private @Nullable String shape(String line) {

        final String trimmed = line.strip();
        if (!trimmed.startsWith("{")) {
            return cut(line);
        }

        final Object parsed;
        try {
            parsed = Json.parse(trimmed);
        } catch (RuntimeException ex) {
            // Not JSON after all, or a partial line. Show it.
            return cut(line);
        }
        if (!(parsed instanceof Map<?, ?> event)) {
            return cut(line);
        }

        final String type = String.valueOf(event.get("type"));
        if (silent.contains(type)) {
            return null;
        }
        return switch (type) {
            case "message_end" -> message(event, line);
            case "tool_execution_start" ->
                    event.get("toolName") instanceof String tool
                            ? call(name(tool), event)
                            : UNREADABLE + cut(line);
            case "tool_execution_end" ->
                    event.get("toolName") instanceof String tool
                            ? result(name(tool), event)
                            : UNREADABLE + cut(line);
            case "agent_end" -> end(event, line);
            default -> unknown(event, type);
        };
    }

    /**
     * The arguments that name what a tool works on, in the order they are read. Only these are
     * shown: another argument may be a file's whole content or a secret a tool was handed.
     */
    private static final List<String> KEY_ARGS =
            List.of(
                    "command",
                    "pattern",
                    "path",
                    "file_path",
                    "filePath",
                    "url",
                    "query",
                    "description");

    /** How many lines of a failed tool's output are shown, so its cause is not cut away. */
    private static final int FAILED_LINES = 3;

    /** A tool's name on one line, without the brackets that could make it read as another mark. */
    private static String name(String tool) {
        return oneLine(tool).replace("[", "").replace("]", "");
    }

    /**
     * A tool call with its key input on one line: a command's first line, a search's pattern, a
     * file's path, a URL, a query or a description; else what it says it intends, or its name.
     */
    private static String call(String tool, Map<?, ?> event) {
        final String input = input(event.get("args"), event.get("intent"));
        return input == null ? "[" + tool + "]" : "[" + tool + "] " + cut(oneLine(input));
    }

    private static @Nullable String input(@Nullable Object args, @Nullable Object intent) {
        if (args instanceof Map<?, ?> map) {
            for (final String key : KEY_ARGS) {
                if (text(map.get(key)) instanceof String given) {
                    return firstLine(given);
                }
            }
        }
        return text(intent);
    }

    /**
     * A tool's result on one line: whether it failed, with its output's first line that is not
     * blank, or its size when it has none - never the whole output. A failed one shows its first
     * few lines, since its cause often follows what it printed first.
     */
    private static String result(String tool, Map<?, ?> event) {
        final String head =
                "["
                        + tool
                        + (LogText.marked(event.get("isError"), LogText.TrueText.ANY_CASE)
                                ? " failed]"
                                : " done]");
        final List<?> content =
                event.get("result") instanceof Map<?, ?> result
                                && result.get("content") instanceof List<?> parts
                        ? parts
                        : List.of();
        final StringBuilder text = new StringBuilder();
        for (final Object part : content) {
            if (part instanceof Map<?, ?> map
                    && "text".equals(map.get("type"))
                    && map.get("text") instanceof String said) {
                text.append(text.isEmpty() ? "" : "\n").append(said);
            }
        }
        if (text.isEmpty() && event.get("result") instanceof Map<?, ?> result) {
            for (final String key : List.of("error", "errorMessage", "message")) {
                if (text(result.get(key)) instanceof String said) {
                    text.append(said);
                    break;
                }
            }
        }
        if (text.isEmpty() && text(event.get("result")) instanceof String said) {
            text.append(said);
        }
        final String shown =
                LogText.marked(event.get("isError"), LogText.TrueText.ANY_CASE)
                        ? firstLines(text.toString(), FAILED_LINES)
                        : firstLine(text.toString());
        if (shown != null) {
            return head + " " + cut(oneLine(shown));
        }
        if (!text.isEmpty()) {
            final long lines = text.toString().lines().count();
            return head + " " + lines + (lines == 1 ? " line" : " lines");
        }
        if (!content.isEmpty()) {
            return head + " " + content.size() + (content.size() == 1 ? " part" : " parts");
        }
        return head;
    }

    /** A text's first lines that are not blank, joined by {@code " | "}, or {@code null}. */
    private static @Nullable String firstLines(String text, int most) {
        final List<String> lines =
                text.lines()
                        .map(String::strip)
                        .filter(line -> !line.isEmpty())
                        .limit(most)
                        .toList();
        return lines.isEmpty() ? null : String.join(" | ", lines);
    }

    /** The words a status uses for a step that went wrong. */
    private static final Set<String> FAILED =
            Set.of("failed", "failure", "error", "killed", "rejected", "denied", "aborted");

    /**
     * An unknown event that reports an error or a warning, as such with its message on one line;
     * any other is dropped. An error is named by the event's type, its level, a status of failure,
     * an error mark, a success that is false (retries that ran out), or an error it carries; a
     * warning by its type or level.
     */
    private static @Nullable String unknown(Map<?, ?> event, String type) {
        final boolean error =
                names(type, "error", "fail", "fatal", "exception")
                        || names(event.get("level"), "error", "fatal")
                        || failure(event.get("status"))
                        || LogText.marked(event.get("isError"), LogText.TrueText.ANY_CASE)
                        || LogText.marked(event.get("is_error"), LogText.TrueText.ANY_CASE)
                        || Boolean.FALSE.equals(event.get("success"))
                        || carries(event.get("error"))
                        || carries(event.get("errorMessage"))
                        || carries(event.get("finalError"))
                        || carries(event.get("errors"));
        final boolean warning = names(type, "warn") || names(event.get("level"), "warn");
        if (!error && !warning) {
            return null;
        }
        return (error ? "[error] " : "[warning] ") + cut(oneLine(troubleText(event, type)));
    }

    private static boolean names(@Nullable Object value, String... words) {
        if (!(value instanceof String text)) {
            return false;
        }
        final String lower = text.toLowerCase(java.util.Locale.ROOT);
        for (final String word : words) {
            if (lower.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static boolean failure(@Nullable Object status) {
        return status instanceof String text
                && FAILED.contains(text.strip().toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * Whether a field holds an error: any text, a flag that is set, a number, a list or an object.
     */
    private static boolean carries(@Nullable Object error) {
        return text(error) != null
                || Boolean.TRUE.equals(error)
                || error instanceof Number
                || error instanceof List<?> list && !list.isEmpty()
                || error instanceof Map<?, ?> map && !map.isEmpty();
    }

    /** The fields an event gives an error in, in the order they are read. */
    private static final List<String> ERROR_KEYS =
            List.of("error", "errorMessage", "finalError", "errors");

    /** What an error says: its own text or message, the event's, the error itself, or its type. */
    private static String troubleText(Map<?, ?> event, String type) {
        for (final String key : ERROR_KEYS) {
            final Object error = event.get(key);
            if (text(error) instanceof String own) {
                return own;
            }
            if (error instanceof Map<?, ?> nested
                    && text(nested.get("message")) instanceof String message) {
                return message;
            }
        }
        if (text(event.get("message")) instanceof String said) {
            return said;
        }
        for (final String key : ERROR_KEYS) {
            if (carries(event.get(key)) && !Boolean.TRUE.equals(event.get(key))) {
                return String.valueOf(event.get(key));
            }
        }
        return type;
    }

    private static @Nullable String text(@Nullable Object value) {
        return value instanceof String said && !said.isBlank() ? said.strip() : null;
    }

    private static @Nullable String message(Map<?, ?> event, String line) {
        if (!(event.get("message") instanceof Map<?, ?> message)) {
            return UNREADABLE + cut(line);
        }
        // The prompt and every tool result end as a message too; the tool call already showed.
        if (!"assistant".equals(message.get("role"))) {
            return null;
        }
        final String failure = failure(message);
        if (failure != null) {
            return "-- error: " + failure;
        }
        if (!(message.get("content") instanceof List<?> content)) {
            return UNREADABLE + cut(line);
        }
        final StringBuilder out = new StringBuilder();
        for (final Object block : content) {
            // Thinking is skipped, and a tool call is shown by its own event.
            if (block instanceof Map<?, ?> map
                    && "text".equals(map.get("type"))
                    && map.get("text") instanceof String text) {
                out.append(text).append(' ');
            }
        }
        final String text = collapse(out.toString());
        return text.isEmpty() ? null : text;
    }

    private static String end(Map<?, ?> event, String line) {
        if (!(event.get("messages") instanceof List<?> messages)) {
            return UNREADABLE + cut(line);
        }
        int turns = 0;
        Map<?, ?> last = null;
        for (final Object item : messages) {
            if (item instanceof Map<?, ?> message && "assistant".equals(message.get("role"))) {
                turns++;
                last = message;
            }
        }
        final String count = turns + (turns == 1 ? " turn" : " turns");
        final String failure = last == null ? null : failure(last);
        if (failure == null) {
            return "-- done, " + count;
        }
        // The agent retries a refusal it judges transient and ends the run again afterwards, so
        // this end is not the last one and must not read like it.
        if (Boolean.TRUE.equals(event.get("willRetry"))) {
            return "-- error, retrying: " + failure + ", " + count;
        }
        return "-- ended with an error: " + failure + ", " + count;
    }

    /**
     * Reads one line for how the run ended: an {@code agent_end} whose last assistant message
     * decides it. An end the agent is about to retry is not the run's end, because another follows
     * it.
     *
     * @param line One raw line of output.
     * @return How the run ended, or {@code null} for a line that is not its end.
     */
    public static @Nullable AgentEnd ended(String line) {
        final String trimmed = line.strip();
        if (!trimmed.startsWith("{")) {
            return null;
        }
        final Object parsed;
        try {
            parsed = Json.parse(trimmed);
        } catch (RuntimeException ex) {
            return null;
        }
        if (!(parsed instanceof Map<?, ?> event)
                || !"agent_end".equals(event.get("type"))
                || Boolean.TRUE.equals(event.get("willRetry"))
                || !(event.get("messages") instanceof List<?> messages)) {
            return null;
        }
        Map<?, ?> last = null;
        for (final Object item : messages) {
            if (item instanceof Map<?, ?> message && "assistant".equals(message.get("role"))) {
                last = message;
            }
        }
        final Map<?, ?> found = last;
        final String failure = found == null ? null : failure(found);
        if (found == null || failure == null) {
            return new AgentEnd(true, "", AgentEnd.AGENT, null);
        }
        // The provider's refusal carries its HTTP status, as a field or at the head of the message
        // ("401: {...}"); without one it is the agent's own stop.
        if (found.get("errorStatus") instanceof Number status) {
            return new AgentEnd(false, failure, AgentEnd.PROVIDER, status.intValue());
        }
        final java.util.regex.Matcher leading = LEADING_STATUS.matcher(failure);
        return leading.find()
                ? new AgentEnd(false, failure, AgentEnd.PROVIDER, Integer.valueOf(leading.group(1)))
                : new AgentEnd(false, failure, AgentEnd.AGENT, null);
    }

    /**
     * Says why an assistant message failed, the way the agent's own text mode does: its error
     * message, or the stop reason when there is none. An aborted run is a failure too; read as
     * done, it looked like a success with nothing in it.
     */
    private static @Nullable String failure(Map<?, ?> message) {
        final Object reason = message.get("stopReason");
        if (!"error".equals(reason) && !"aborted".equals(reason)) {
            return null;
        }
        if (message.get("errorMessage") instanceof String said && !said.isBlank()) {
            return printableLine(collapse(said));
        }
        return "request " + reason;
    }

    /**
     * Makes a text fit to print as one line of the log: a line break of any kind - a Unicode
     * separator included - becomes a blank, so it cannot pass for a line of its own; the invisible
     * marks that turn text around are dropped; and so is every control character but a tab, since
     * what the formatter returns reaches a person's terminal, where an escape sequence moves the
     * cursor, clears the screen or, as OSC 52, writes the clipboard.
     */
    private static String printableLine(String text) {
        return text.replaceAll("[\\n\\r\\u000B\\f\\u0085\\u2028\\u2029]+", " ")
                .replaceAll("\\p{Cf}", "")
                .replaceAll("[\\p{Cc}&&[^\\t]]", "");
    }

    private static String collapse(String text) {
        return cut(text.strip().replaceAll("\\s+", " "));
    }
}
