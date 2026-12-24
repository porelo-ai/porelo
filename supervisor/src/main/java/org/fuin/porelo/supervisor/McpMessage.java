package org.fuin.porelo.supervisor;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.contracts.base.JsonException;
import org.fuin.porelo.contracts.base.StrictJson;
import org.jspecify.annotations.Nullable;

/**
 * One JSON-RPC message between a task and an MCP server, read as strictly as its bytes allow: a
 * message two readers could take for two different ones is no message here.
 *
 * @param json The message.
 * @param raw Its bytes, as they came.
 */
public record McpMessage(Map<?, ?> json, byte[] raw) {

    /** A body that is no message; its text never repeats anything of the body. */
    static final class Unreadable extends Exception {

        private static final long serialVersionUID = 1L;

        Unreadable(final String why) {
            super(why);
        }
    }

    /**
     * What one body or event holds.
     *
     * @param batch Whether the messages stand in an array.
     * @param messages The messages, at least one.
     */
    record Body(boolean batch, List<McpMessage> messages) {}

    /** The lists an answer may hold, each by its member of the result. */
    private static final Map<String, String> LISTS =
            Map.of(
                    "tools/list", "tools",
                    "resources/list", "resources",
                    "resources/templates/list", "resourceTemplates",
                    "prompts/list", "prompts");

    /** Most messages in one batch: each is judged, remembered and journaled by itself. */
    static final int BATCH = 256;

    /** The members of a message this class goes by, as those of its parts below. */
    private static final Set<String> MEMBERS =
            Set.of("jsonrpc", "id", "method", "params", "result", "error");

    private static final Set<String> PARAMETERS =
            Set.of("name", "uri", "arguments", "cursor", "taskId", "ref");

    private static final Set<String> RESULTS =
            Set.of("tools", "resources", "resourceTemplates", "prompts", "nextCursor", "isError");

    /**
     * Reads a body.
     *
     * @param body Its bytes.
     * @return Its messages.
     * @throws Unreadable If it is not JSON, holds a member twice or is no message.
     */
    static Body read(final byte[] body) throws Unreadable {
        final Object read;
        try {
            read = StrictJson.parse(body);
        } catch (final JsonException ex) {
            throw new Unreadable("it is no JSON, or a member stands in it twice");
        }
        if (!(read instanceof List<?> list)) {
            return new Body(false, List.of(message(read, body)));
        }
        if (list.isEmpty()) {
            throw new Unreadable("it is an empty batch");
        }
        if (list.size() > BATCH) {
            throw new Unreadable("it is a batch of more than " + BATCH + " messages");
        }
        final List<byte[]> parts = elements(body);
        final List<McpMessage> messages = new ArrayList<>();
        for (int at = 0; at < list.size(); at++) {
            messages.add(message(list.get(at), parts.get(at)));
        }
        return new Body(true, List.copyOf(messages));
    }

    private static McpMessage message(final @Nullable Object read, final byte[] raw)
            throws Unreadable {
        if (!(read instanceof Map<?, ?> json) || !"2.0".equals(json.get("jsonrpc"))) {
            throw new Unreadable("it is no JSON-RPC message");
        }
        // Some readers match a member's name whatever its case, and take the last of the two.
        distinct(json, MEMBERS);
        if (json.get("params") instanceof Map<?, ?> params) {
            distinct(params, PARAMETERS);
        }
        if (json.get("result") instanceof Map<?, ?> result) {
            distinct(result, RESULTS);
        }
        final Object id = json.get("id");
        final boolean identified = id instanceof String || id instanceof Number;
        if (json.containsKey("method")) {
            final boolean answers = json.containsKey("result") || json.containsKey("error");
            if (!(json.get("method") instanceof String)
                    || answers
                    || json.containsKey("id") && !identified) {
                throw new Unreadable("it is no JSON-RPC request");
            }
        } else if (json.containsKey("result") == json.containsKey("error")
                || json.containsKey("result") && !identified
                || id != null && !identified) {
            throw new Unreadable("it is no JSON-RPC answer");
        }
        return new McpMessage(json, raw);
    }

    /**
     * Refuses a member written twice in two spellings, and one that is the protocol's own but for
     * its case: such a reader takes it for the member this one does not see.
     */
    private static void distinct(final Map<?, ?> members, final Set<String> known)
            throws Unreadable {
        final Set<String> seen = new HashSet<>();
        for (final Object name : members.keySet()) {
            if (!seen.add(String.valueOf(name).toLowerCase(Locale.ROOT))) {
                throw new Unreadable("a member stands in it twice, in two spellings");
            }
            for (final String each : known) {
                if (each.equalsIgnoreCase(String.valueOf(name)) && !each.equals(name)) {
                    throw new Unreadable("a member of the protocol is spelled in another case");
                }
            }
        }
    }

    /** Cuts the elements out of a JSON array that was parsed before, each as it was written. */
    private static List<byte[]> elements(final byte[] array) {
        final List<byte[]> parts = new ArrayList<>();
        int depth = 0;
        int from = 0;
        boolean text = false;
        for (int at = 0; at < array.length; at++) {
            final byte each = array[at];
            if (text) {
                if (each == '\\') {
                    at++;
                } else if (each == '"') {
                    text = false;
                }
                continue;
            }
            switch (each) {
                case '"' -> text = true;
                case '[', '{' -> {
                    if (depth++ == 0) {
                        from = at + 1;
                    }
                }
                case ']', '}' -> {
                    if (--depth == 0) {
                        parts.add(java.util.Arrays.copyOfRange(array, from, at));
                    }
                }
                case ',' -> {
                    if (depth == 1) {
                        parts.add(java.util.Arrays.copyOfRange(array, from, at));
                        from = at + 1;
                    }
                }
                default -> {}
            }
        }
        return parts;
    }

    /**
     * Returns the message's id.
     *
     * @return A text or a number, or {@code null} for a notification.
     */
    public @Nullable Object id() {
        return json.get("id");
    }

    /**
     * Returns the method asked for.
     *
     * @return The method, or {@code null} for an answer.
     */
    public @Nullable String method() {
        return json.get("method") instanceof String method ? method : null;
    }

    /**
     * Returns the tool, prompt or resource a request names.
     *
     * @return The name, or a resource's address; {@code null} when the method names none.
     */
    public @Nullable String name() {
        final String method = method();
        if (method == null) {
            return null;
        }
        final Object named =
                switch (method) {
                    case "tools/call", "prompts/get" -> params().get("name");
                    case "resources/read", "resources/subscribe", "resources/unsubscribe" ->
                            params().get("uri");
                    default -> null;
                };
        return named instanceof String name ? name : null;
    }

    /**
     * Returns what the header {@code Mcp-Name} of a request says: its name, or the task's id for a
     * method that is about one.
     *
     * @return The text, or {@code null} when the message has none.
     */
    @Nullable String headerName() {
        final String method = method();
        if (method != null && method.startsWith("tasks/")) {
            return params().get("taskId") instanceof String id ? id : null;
        }
        return name();
    }

    /**
     * Returns the request's parameters.
     *
     * @return The parameters, empty when it has none by name.
     */
    public Map<?, ?> params() {
        return json.get("params") instanceof Map<?, ?> params ? params : Map.of();
    }

    /**
     * Returns an answer's result.
     *
     * @return The result, or {@code null} for an error, another message or a result that is no
     *     object.
     */
    public @Nullable Map<?, ?> result() {
        return json.get("result") instanceof Map<?, ?> result ? result : null;
    }

    /**
     * Returns which list an answer holds: by the request it answers, or by its shape when that is
     * not known, as on a resumed stream.
     *
     * @param asked The request, or {@code null}.
     * @return The member of the result that holds the list, or {@code null} for no list.
     */
    public @Nullable String list(final @Nullable McpMessage asked) {
        final Map<?, ?> result = result();
        if (result == null) {
            return null;
        }
        if (asked != null) {
            final String member = LISTS.get(String.valueOf(asked.method()));
            return member != null && result.containsKey(member) ? member : null;
        }
        return LISTS.values().stream()
                .filter(member -> result.get(member) instanceof List<?>)
                .findFirst()
                .orElse(null);
    }

    /** Without anything the message says, as a line must never carry an argument or a result. */
    @Override
    public String toString() {
        return "McpMessage[" + raw.length + " bytes]";
    }
}
