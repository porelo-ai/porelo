package org.fuin.porelo.core.project;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * What a task of a project may do through its MCP endpoint, as the project's signed file allows it
 * in its {@code mcp} section and its top-level {@code signed} list: which of the daemon's calls the
 * endpoint carries, and the limits on a task started through it.
 *
 * @param methods The methods the endpoint carries, by name without the contract, in the order
 *     written.
 * @param agents Each agent a task started through it may use, to the models it may be asked for; an
 *     empty list allows any model.
 * @param tasks The most tasks one task may have running through it at once.
 * @param minutes The longest run a task started through it may be given, in minutes.
 * @param signed The services a task of the project may have sign its requests, by name; none when
 *     the file does not say.
 * @param releases What of each of those services a task may be granted, by the service's name; one
 *     without an entry releases nothing.
 */
public record McpEndpoint(
        List<String> methods,
        Map<String, List<String>> agents,
        int tasks,
        int minutes,
        List<String> signed,
        Map<String, ToolRelease> releases) {

    /** What a service's name looks like under the top-level {@code signed}. */
    public static final java.util.regex.Pattern SERVICE =
            java.util.regex.Pattern.compile("[a-z][a-z0-9-]{0,31}");

    /** The most tasks one task may have running at once when the file does not say. */
    public static final int DEFAULT_TASKS = 6;

    /** The longest run when the file does not say, in minutes. */
    public static final int DEFAULT_MINUTES = 240;

    /**
     * Constructor.
     *
     * @param methods The methods.
     * @param agents The agents to their models.
     * @param tasks The most tasks at once.
     * @param minutes The longest run.
     * @param signed The services it signs for.
     * @param releases What of each of them may be granted.
     */
    public McpEndpoint {
        releases = Collections.unmodifiableMap(new LinkedHashMap<>(releases));
        methods = List.copyOf(methods);
        signed = List.copyOf(signed);
        final Map<String, List<String>> copied = new LinkedHashMap<>();
        agents.forEach((agent, models) -> copied.put(agent, List.copyOf(models)));
        agents = Collections.unmodifiableMap(copied);
    }

    /**
     * Constructor for a project that releases nothing of the services it signs for.
     *
     * @param methods The methods.
     * @param agents The agents to their models.
     * @param tasks The most tasks at once.
     * @param minutes The longest run.
     * @param signed The services it signs for.
     */
    public McpEndpoint(
            final List<String> methods,
            final Map<String, List<String>> agents,
            final int tasks,
            final int minutes,
            final List<String> signed) {
        this(methods, agents, tasks, minutes, signed, Map.of());
    }

    /**
     * Tells whether a task of the project may have a request signed for a service.
     *
     * @param service The service's name.
     * @return Whether the project lists it under the top-level {@code signed}.
     */
    public boolean signsFor(final String service) {
        return signed.contains(service);
    }

    /**
     * Tells whether a task started through the endpoint may use an agent and a model.
     *
     * @param agent The agent, by the name {@code porelo agents} lists.
     * @param model The model asked for, or {@code null} for the agent's own default.
     * @return Whether the agent is allowed, and the model with it: any model when its list is
     *     empty, otherwise one named on it. An agent whose models are listed is not started on its
     *     own default, which the file cannot see.
     */
    public boolean allows(final String agent, final @Nullable String model) {
        final List<String> models = agents.get(agent);
        if (models == null) {
            return false;
        }
        return models.isEmpty() || model != null && models.contains(model);
    }

    /**
     * Returns the allowed agents and models as a refusal names them.
     *
     * @return One entry per agent, {@code agent} alone for any model, otherwise {@code agent:model}
     *     per model.
     */
    public List<String> allowed() {
        final List<String> allowed = new java.util.ArrayList<>();
        agents.forEach(
                (agent, models) -> {
                    if (models.isEmpty()) {
                        allowed.add(agent);
                    } else {
                        models.forEach(model -> allowed.add(agent + ":" + model));
                    }
                });
        return List.copyOf(allowed);
    }
}
