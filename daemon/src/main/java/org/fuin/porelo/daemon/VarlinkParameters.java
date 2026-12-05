package org.fuin.porelo.daemon;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.task.TaskLaunch;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.jspecify.annotations.Nullable;

/**
 * Reads the typed parameters of a daemon call: the one place a method's text, number, flag and list
 * parameters are taken from the map a caller sent.
 */
final class VarlinkParameters {

    private VarlinkParameters() {}

    /**
     * Returns a list of strings a call carried, empty when it carried none.
     *
     * @param parameters What the call carried.
     * @param name Parameter to read.
     * @return The values, never {@code null}.
     */
    static List<String> strings(Map<String, Object> parameters, String name) {
        if (!(parameters.get(name) instanceof List<?> values)) {
            return List.of();
        }
        return values.stream().map(String::valueOf).toList();
    }

    static Map<String, String> credentials(Map<String, Object> parameters) {
        final Map<String, String> credentials = new LinkedHashMap<>();
        if (parameters.get("credentials") instanceof Map<?, ?> named) {
            named.forEach(
                    (entry, destination) ->
                            credentials.put(String.valueOf(entry), String.valueOf(destination)));
        }
        return credentials;
    }

    /**
     * Reads the values a call hands in, each with its origin as the client says it: the client read
     * them where its person is, from a form, a file or its own environment.
     *
     * @param parameters The call's parameters.
     * @return Each value with its origin; empty when the call names none.
     */
    static Map<String, org.fuin.porelo.core.project.Parameters.Given> values(
            Map<String, Object> parameters) {
        final Map<String, org.fuin.porelo.core.project.Parameters.Given> values =
                new LinkedHashMap<>();
        if (parameters.get("parameters") instanceof Map<?, ?> named) {
            named.forEach(
                    (name, value) -> {
                        if (value instanceof Map<?, ?> fields) {
                            final Object origin = fields.get("origin");
                            values.put(
                                    String.valueOf(name),
                                    new org.fuin.porelo.core.project.Parameters.Given(
                                            String.valueOf(fields.get("value")),
                                            origin == null || String.valueOf(origin).isBlank()
                                                    ? "client"
                                                    : String.valueOf(origin)));
                        }
                    });
        }
        return values;
    }

    /**
     * The issues and phases a start or its question names: a list of them, or one pair as an older
     * client sends it.
     *
     * @param parameters The call's parameters.
     * @return The work, or {@code null} when none was given; refused or not by its own rule.
     * @throws VarlinkException {@code InvalidParameter} for a value that is neither, or a pair
     *     whose issue or phase is no string.
     */
    static org.fuin.porelo.app.task.@Nullable TaskWorkList work(Map<String, Object> parameters) {
        try {
            return org.fuin.porelo.app.task.TaskWorkList.of(parameters.get("work"));
        } catch (IllegalArgumentException ex) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "work"));
        }
    }

    /**
     * The reasoning effort a start asks for: a string or nothing, never another value.
     *
     * @param parameters The call's parameters.
     * @return The effort, or {@code null} when none was given.
     * @throws VarlinkException {@code InvalidParameter} for a value that is no string.
     */
    static @Nullable String effort(Map<String, Object> parameters) {
        final Object given = parameters.get("effort");
        if (given == null) {
            return null;
        }
        if (!(given instanceof String effort)) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "effort"));
        }
        return effort;
    }

    /**
     * The files a start gives its task: a map of strings to strings or nothing, never another
     * value.
     *
     * @param parameters The call's parameters.
     * @return File name to text, in the order sent; empty when none are given.
     */
    static Map<String, String> givenFiles(Map<String, Object> parameters) {
        final Object value = parameters.get("given");
        if (value == null) {
            return Map.of();
        }
        final VarlinkException invalid =
                new VarlinkException(
                        "org.varlink.service.InvalidParameter", Map.of("parameter", "given"));
        if (!(value instanceof Map<?, ?> files)) {
            throw invalid;
        }
        final Map<String, String> given = new java.util.LinkedHashMap<>();
        for (final Map.Entry<?, ?> each : files.entrySet()) {
            if (!(each.getKey() instanceof String name)
                    || !(each.getValue() instanceof String text)) {
                throw invalid;
            }
            given.put(name, text);
        }
        return given;
    }

    /** The name of the file a start hands back: a string or nothing, never another value. */
    static @Nullable String resultName(Map<String, Object> parameters) {
        final Object value = parameters.get("result");
        if (value == null || value instanceof String) {
            return (String) value;
        }
        throw new VarlinkException(
                "org.varlink.service.InvalidParameter", Map.of("parameter", "result"));
    }

    /**
     * Returns the number of subagents a start asks for.
     *
     * @param parameters The call's parameters.
     * @return The number, or {@code null} when none was given.
     * @throws VarlinkException If one was given that is no whole number from 0 up, which Start
     *     refuses before it gets here ({@link #subagentsRefused}).
     */
    static @Nullable Integer subagents(Map<String, Object> parameters) {
        final Object given = parameters.get("subagents");
        if (given == null) {
            return null;
        }
        final Integer subagents = org.fuin.porelo.agent.api.SubagentLimit.wholeNumber(given);
        if (subagents == null) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "subagents"));
        }
        return subagents;
    }

    /**
     * Returns the time limit a start gives its run.
     *
     * @param parameters The call's parameters.
     * @return The minutes, {@link TaskLaunch#DEFAULT_MINUTES} only when none was given.
     * @throws VarlinkException If one was given that is no whole number from 1 up, which Start
     *     refuses before it gets here ({@link #minutesRefused}).
     */
    static int minutes(Map<String, Object> parameters) {
        final Object given = parameters.get("minutes");
        if (given == null) {
            return TaskLaunch.DEFAULT_MINUTES;
        }
        final Integer minutes = org.fuin.porelo.app.model.RunLimit.wholeMinutes(given);
        if (minutes == null) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "minutes"));
        }
        return minutes;
    }

    /** Keeps an explicitly empty short spelling available for the shared validator to refuse. */
    static @Nullable String shortName(Map<String, Object> parameters) {
        final Object value = parameters.get("short");
        if (value == null) return null;
        if (value instanceof String name) return name;
        throw new VarlinkException(
                "org.varlink.service.InvalidParameter", Map.of("parameter", "short"));
    }

    /**
     * Reads an optional string parameter as {@code null} rather than as the empty string.
     *
     * @param parameters The call's parameters.
     * @param name Parameter to read.
     * @return Its value, or {@code null} when it was not given.
     */
    static @org.jspecify.annotations.Nullable String empty(
            Map<String, Object> parameters, String name) {
        final String value = text(parameters, name);
        return value.isEmpty() ? null : value;
    }

    static String text(Map<String, Object> parameters, String name) {
        final Object value = parameters.get(name);
        return value instanceof String string ? string : "";
    }

    /**
     * Reads a parameter that becomes an argument of another program - a URL, an upstream, a host -
     * refusing one that would be read there as an option.
     *
     * <p>git and ssh-keyscan take these as positional arguments, and a value starting with a dash
     * is an option to them: {@code --upload-pack=...} is a command git runs.
     *
     * @param parameters What the call carried.
     * @param name Parameter to read.
     * @return Its value, or "" when absent.
     * @throws VarlinkException {@code InvalidParameter} for a value that starts with a dash.
     */
    static String address(Map<String, Object> parameters, String name) {
        final String value = text(parameters, name);
        if (value.startsWith("-")) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", name));
        }
        return value;
    }

    /**
     * Reads a boolean parameter, treating anything else as false.
     *
     * @param parameters What the call carried.
     * @param name Parameter to read.
     * @return Its value, or {@code false}.
     */
    /**
     * Reads an optional string parameter, answering {@code null} when it was not given.
     *
     * <p>Distinct from {@link #text}, which answers "". Here the difference carries meaning: no
     * agent named means "the only one installed", while an empty name is a name nothing matches.
     *
     * @param parameters What the call carried.
     * @param name Parameter to read.
     * @return Its value, or {@code null}.
     */
    @org.jspecify.annotations.Nullable
    static String absent(Map<String, Object> parameters, String name) {
        return parameters.get(name) instanceof String string && !string.isBlank() ? string : null;
    }

    static boolean flag(Map<String, Object> parameters, String name) {
        return Boolean.TRUE.equals(parameters.get(name));
    }
}
