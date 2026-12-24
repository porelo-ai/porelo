package org.fuin.porelo.supervisor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.fuin.porelo.core.project.ToolRelease;
import org.fuin.porelo.core.project.ToolRelease.Kind;
import org.jspecify.annotations.Nullable;

/**
 * Holds a task to what it was granted of one MCP server outside of Porelo, and of that to what the
 * project file still releases, in both revisions of the protocol. The task passes only a closed
 * list of methods: some as they are, some with the answer's list cut, some judged by the name,
 * address or id they carry; every other one is refused.
 *
 * <p>The server's key is shared by all tasks of the project, so what the server keeps for one task
 * is reached by the ids it gave this task alone. They are kept in memory: a gateway started again
 * knows none.
 */
public final class McpGrantJudge implements McpJudge {

    /** Most ids of long calls kept, the newest. */
    static final int CALLS = 1024;

    /** Longest name repeated to the task, in characters. */
    private static final int SHOWN = 200;

    private static final int METHOD_NOT_FOUND = -32601;

    private static final int INVALID_PARAMS = -32602;

    private static final int INVALID_REQUEST = -32600;

    private static final int INTERNAL_ERROR = -32603;

    /** The protocol's own code for a sampling request the person's side turned down. */
    private static final int SAMPLING_REFUSED = -1;

    private static final String SAMPLING = "sampling/createMessage";

    private static final String NO_SAMPLING = "sampling is not granted to this task";

    private static final String NO_FILE =
            "the project file cannot be read, so nothing of this server is allowed";

    /** Most ids of the server's requests kept that the gateway answered itself, the newest. */
    private static final int ANSWERED = 1024;

    private static final Set<String> ENVELOPE =
            Set.of("jsonrpc", "id", "method", "params", "result", "error");

    private static final Set<String> PASSED =
            Set.of(
                    "initialize",
                    "ping",
                    "server/discover",
                    "logging/setLevel",
                    // Their answers are cut.
                    "tools/list",
                    "resources/list",
                    "resources/templates/list",
                    "prompts/list",
                    "notifications/initialized",
                    "notifications/cancelled",
                    "notifications/progress",
                    "notifications/roots/list_changed",
                    "notifications/tasks/status");

    /** The other methods of the protocol, judged by what they carry or refused. */
    private static final Set<String> NAMED =
            Set.of(
                    "tools/call",
                    "resources/read",
                    "resources/subscribe",
                    "resources/unsubscribe",
                    "prompts/get",
                    "completion/complete",
                    "subscriptions/listen",
                    "tasks/get",
                    "tasks/result",
                    "tasks/update",
                    "tasks/cancel",
                    "tasks/list",
                    "roots/list",
                    "elicitation/create",
                    SAMPLING);

    /** What a server may ask the task beside sampling. */
    private static final Set<String> ASKED = Set.of("ping", "roots/list", "elicitation/create");

    /** What a server may ask for inside a result beside sampling. */
    private static final Set<String> INPUT = Set.of("roots/list", "elicitation/create");

    private static final String INPUTS = "inputRequests";

    /**
     * A list of a result.
     *
     * @param method The method that asks for it.
     * @param member The result's member that holds it.
     * @param kind What it lists.
     * @param name The member of an entry it is judged by.
     */
    private record Listed(String method, String member, Kind kind, String name) {}

    private static final List<Listed> LISTS =
            List.of(
                    new Listed("tools/list", "tools", Kind.TOOL, "name"),
                    new Listed("resources/list", "resources", Kind.RESOURCE, "uri"),
                    new Listed(
                            "resources/templates/list",
                            "resourceTemplates",
                            Kind.RESOURCE,
                            "uriTemplate"),
                    new Listed("prompts/list", "prompts", Kind.PROMPT, "name"));

    /** The members of a result that are read here. */
    private static final Set<String> READ =
            Set.of("tools", "resources", "resourceTemplates", "prompts", INPUTS);

    private final ToolRelease grant;

    private final Supplier<@Nullable ToolRelease> released;

    /** The ids of the long calls the server gave this task. */
    private final Set<String> calls;

    /** The ids of the server's requests the gateway answered itself. */
    private final Set<Object> answered;

    /**
     * Creates the judge of one task at one server.
     *
     * @param grant What the task's start was granted of the server.
     * @param released Reads what the project file releases of the server now, or {@code null} when
     *     the file cannot be read; then nothing is allowed.
     */
    public McpGrantJudge(final ToolRelease grant, final Supplier<@Nullable ToolRelease> released) {
        this(grant, released, new LinkedHashSet<>(), new LinkedHashSet<>());
    }

    private McpGrantJudge(
            final ToolRelease grant,
            final Supplier<@Nullable ToolRelease> released,
            final Set<String> calls,
            final Set<Object> answered) {
        this.grant = grant;
        this.released = released;
        this.calls = calls;
        this.answered = answered;
    }

    @Override
    public McpJudge reading() {
        return new McpGrantJudge(grant, new Once(released), calls, answered);
    }

    /** Reads the file at the first question and keeps that answer. */
    private static final class Once implements Supplier<@Nullable ToolRelease> {

        private final Supplier<@Nullable ToolRelease> file;

        private boolean read;

        private @Nullable ToolRelease kept;

        Once(final Supplier<@Nullable ToolRelease> file) {
            this.file = file;
        }

        @Override
        public @Nullable ToolRelease get() {
            if (!read) {
                kept = file.get();
                read = true;
            }
            return kept;
        }
    }

    /**
     * Returns a method as the journal may hold it.
     *
     * @param method What the task named, or {@code null}.
     * @return It when it is one of the protocol's, else {@code unknown}.
     */
    static String known(final @Nullable String method) {
        return method != null && (PASSED.contains(method) || NAMED.contains(method))
                ? method
                : "unknown";
    }

    private boolean allows(final Kind kind, final @Nullable String name) {
        return ToolRelease.allowed(grant, released.get(), kind, name, null);
    }

    @Override
    public boolean names(final String tool) {
        return grant.tools().names().contains(tool);
    }

    @Override
    public Decision fromTask(final McpMessage message) {
        if (!spelled(message.json(), ENVELOPE)) {
            return new Refuse(INVALID_REQUEST, "the message spells a member in another way");
        }
        final String method = message.method();
        if (method == null && message.id() != null) {
            synchronized (answered) {
                if (answered.contains(message.id())) {
                    return new Drop();
                }
            }
        }
        if (method == null || PASSED.contains(method)) {
            return new Pass();
        }
        final Map<?, ?> params = message.params();
        return switch (method) {
            case "tools/call" -> named(method, Kind.TOOL, params, "name");
            case "resources/read", "resources/subscribe", "resources/unsubscribe" ->
                    named(method, Kind.RESOURCE, params, "uri");
            case "prompts/get" -> named(method, Kind.PROMPT, params, "name");
            case "completion/complete" -> completion(method, params);
            case "subscriptions/listen" -> listen(method, params);
            case "tasks/get", "tasks/result", "tasks/update", "tasks/cancel" ->
                    call(method, text(params, "taskId"));
            default ->
                    new Refuse(
                            METHOD_NOT_FOUND,
                            "the gateway does not pass the method '" + shown(method) + "'");
        };
    }

    private Decision named(
            final String method, final Kind kind, final Map<?, ?> params, final String member) {
        return named(method, kind, text(params, member));
    }

    private Decision named(final String method, final Kind kind, final @Nullable String name) {
        if (name == null) {
            return unnamed(method);
        }
        if (released.get() == null) {
            return new Refuse(INTERNAL_ERROR, NO_FILE);
        }
        return allows(kind, name)
                ? new Pass()
                : new Refuse(
                        INVALID_PARAMS,
                        "the "
                                + kind.word()
                                + " '"
                                + shown(name)
                                + "' is not granted to this task");
    }

    private static Refuse unnamed(final String method) {
        return new Refuse(INVALID_PARAMS, method + " does not say readably what it is for");
    }

    private Decision completion(final String method, final Map<?, ?> params) {
        // A reference with both a name and an address is judged by neither.
        if (!(value(params, "ref") instanceof Map<?, ?> ref)) {
            return unnamed(method);
        }
        if ("ref/prompt".equals(ref.get("type"))
                && Set.of("type", "name", "title").containsAll(ref.keySet())) {
            return named(method, Kind.PROMPT, ref, "name");
        }
        if ("ref/resource".equals(ref.get("type"))
                && Set.of("type", "uri").containsAll(ref.keySet())) {
            return named(method, Kind.RESOURCE, ref, "uri");
        }
        return unnamed(method);
    }

    private Decision listen(final String method, final Map<?, ?> params) {
        if (!(value(params, "notifications") instanceof Map<?, ?> filter)) {
            return unnamed(method);
        }
        for (final Map.Entry<?, ?> each : filter.entrySet()) {
            final String member = String.valueOf(each.getKey());
            final Decision decision =
                    switch (member) {
                        case "toolsListChanged", "promptsListChanged", "resourcesListChanged" ->
                                new Pass();
                        case "resourceSubscriptions" ->
                                all(
                                        method,
                                        each.getValue(),
                                        address -> named(method, Kind.RESOURCE, address));
                        case "taskIds" -> all(method, each.getValue(), id -> call(method, id));
                        default ->
                                new Refuse(
                                        INVALID_PARAMS,
                                        "the gateway does not pass a subscription to '"
                                                + shown(member)
                                                + "'");
                    };
            if (!(decision instanceof Pass)) {
                return decision;
            }
        }
        return new Pass();
    }

    private static Decision all(
            final String method,
            final @Nullable Object listed,
            final java.util.function.Function<String, Decision> judged) {
        if (!(listed instanceof List<?> list)) {
            return unnamed(method);
        }
        for (final Object each : list) {
            final Decision decision =
                    each instanceof String name ? judged.apply(name) : unnamed(method);
            if (!(decision instanceof Pass)) {
                return decision;
            }
        }
        return new Pass();
    }

    private Decision call(final String method, final @Nullable String id) {
        if (id == null) {
            return unnamed(method);
        }
        synchronized (calls) {
            if (calls.contains(id)) {
                return new Pass();
            }
        }
        return new Refuse(
                INVALID_PARAMS,
                method
                        + ": the gateway knows no call of this task with the id '"
                        + shown(id)
                        + "'; call the tool again");
    }

    @Override
    public Decision fromServer(final McpMessage message, final @Nullable McpMessage asked) {
        final String method = message.method();
        if (!spelled(message.json(), ENVELOPE)) {
            return method == null ? unreadable() : new Drop();
        }
        if (method != null) {
            return message.id() == null
                    ? told(method, message.params())
                    : asked(message.id(), asks(method));
        }
        if (message.json().containsKey("error")) {
            return new Pass();
        }
        final Map<?, ?> result = message.result();
        if (result == null || !spelled(result, READ)) {
            return unreadable();
        }
        final Refuse input = input(result);
        if (input != null) {
            return input;
        }
        final Decision decision = cut(result, asked);
        if (asked == null || "tools/call".equals(asked.method())) {
            keep(result);
        }
        return decision;
    }

    /** A notification; one that carries a request for input is held to the same as a result. */
    private Decision told(final String method, final Map<?, ?> params) {
        return method.startsWith("notifications/")
                        && spelled(params, Set.of(INPUTS))
                        && input(params) == null
                ? new Pass()
                : new Drop();
    }

    /** Keeps which of the server's requests have their answer, so the task gives no second one. */
    private Decision asked(final Object id, final Decision decision) {
        synchronized (answered) {
            answered.remove(id);
            if (decision instanceof Answer) {
                answered.add(id);
                if (answered.size() > ANSWERED) {
                    answered.remove(answered.iterator().next());
                }
            }
        }
        return decision;
    }

    private Decision asks(final String method) {
        if (method.equals(SAMPLING)) {
            return allows(Kind.SAMPLING, null)
                    ? new Pass()
                    : new Answer(SAMPLING_REFUSED, NO_SAMPLING);
        }
        return ASKED.contains(method)
                ? new Pass()
                : new Answer(METHOD_NOT_FOUND, "the gateway does not pass this method to a task");
    }

    /** Returns why what a result asks the task for may not reach it, or {@code null}. */
    private @Nullable Refuse input(final Map<?, ?> result) {
        if (!result.containsKey(INPUTS)) {
            return null;
        }
        if (!(result.get(INPUTS) instanceof Map<?, ?> requests)) {
            return unreadable();
        }
        for (final Object each : requests.values()) {
            final String method =
                    each instanceof Map<?, ?> request ? text(request, "method") : null;
            if (method == null) {
                return unreadable();
            }
            if (method.equals(SAMPLING)) {
                if (!allows(Kind.SAMPLING, null)) {
                    return new Refuse(
                            INVALID_REQUEST, "the server asks for sampling, and " + NO_SAMPLING);
                }
            } else if (!INPUT.contains(method)) {
                return new Refuse(
                        INVALID_REQUEST,
                        "the server asks for '"
                                + shown(method)
                                + "', which the gateway does not pass");
            }
        }
        return null;
    }

    /** Cuts every list a result holds, whatever was asked: on a resumed stream nobody knows. */
    private Decision cut(final Map<?, ?> result, final @Nullable McpMessage asked) {
        final Map<Object, @Nullable Object> other = new LinkedHashMap<>(result);
        boolean same = true;
        for (final Listed list : LISTS) {
            if (!(result.get(list.member()) instanceof List<?> entries)) {
                if (result.containsKey(list.member())
                        || asked != null && list.method().equals(asked.method())) {
                    return unreadable();
                }
                continue;
            }
            if (released.get() == null) {
                return new Refuse(INTERNAL_ERROR, NO_FILE);
            }
            final List<@Nullable Object> granted = new ArrayList<>();
            for (final Object each : entries) {
                final String name =
                        each instanceof Map<?, ?> entry ? text(entry, list.name()) : null;
                if (name != null && allows(list.kind(), name)) {
                    granted.add(each);
                }
            }
            if (granted.size() < entries.size()) {
                same = false;
                other.put(list.member(), granted);
            }
        }
        return same ? new Pass() : new Replace(other);
    }

    /**
     * Keeps the id of a long call: in {@code task} in one revision, beside its type in the other.
     */
    private void keep(final Map<?, ?> result) {
        final Object id =
                result.get("task") instanceof Map<?, ?> task
                        ? task.get("taskId")
                        : "task".equals(result.get("resultType")) ? result.get("taskId") : null;
        if (!(id instanceof String given) || given.length() > McpMemory.ID_LIMIT) {
            return;
        }
        synchronized (calls) {
            calls.remove(given);
            calls.add(given);
            if (calls.size() > CALLS) {
                calls.remove(calls.iterator().next());
            }
        }
    }

    private static Refuse unreadable() {
        return new Refuse(INTERNAL_ERROR, "the MCP server's answer cannot be read");
    }

    /** Returns a member that is a text and stands there in no other spelling too. */
    private static @Nullable String text(final Map<?, ?> members, final String name) {
        return value(members, name) instanceof String text ? text : null;
    }

    private static @Nullable Object value(final Map<?, ?> members, final String name) {
        return spelled(members, Set.of(name)) ? members.get(name) : null;
    }

    /** Whether no member is one of the names but for its case, which some readers pass over. */
    private static boolean spelled(final Map<?, ?> members, final Set<String> names) {
        for (final Object each : members.keySet()) {
            final String member = String.valueOf(each);
            if (!names.contains(member) && names.stream().anyMatch(member::equalsIgnoreCase)) {
                return false;
            }
        }
        return true;
    }

    /** A name of the task's or the server's choosing, short and without anything unprintable. */
    private static String shown(final String name) {
        final String cut = name.length() > SHOWN ? name.substring(0, SHOWN) : name;
        return cut.replaceAll("[\\p{C}\\p{Zl}\\p{Zp}]", "?") + (cut.equals(name) ? "" : "...");
    }
}
