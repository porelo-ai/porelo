package org.fuin.porelo.app.task;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.core.project.ToolRelease;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Option;

/** What {@code porelo task start} was typed of what the task may call of a service or server. */
final class GrantOptions {

    @Option(
            names = "--grant-tool",
            paramLabel = "<service>=<tool>",
            description =
                    "A tool the task may call of a service it signs for or of an outside MCP server."
                            + " Repeatable; a start that names no grant takes all the project file"
                            + " releases, one that names any takes only those.")
    private @Nullable List<String> tools;

    @Option(
            names = "--grant-pattern",
            paramLabel = "<service>=<regex>",
            description =
                    "The tools of a service or server the task may call, as a regular"
                            + " expression that matches the whole name. Repeatable.")
    private @Nullable List<String> patterns;

    @Option(
            names = "--grant-access",
            paramLabel = "<service>=<access>",
            description =
                    "Lets the task call every tool of a service that only reads (read), or every"
                            + " tool (write). Repeatable, once per service; not for an outside MCP"
                            + " server.")
    private @Nullable List<String> access;

    /** The options typed, by name. */
    List<String> named() {
        final List<String> named = new ArrayList<>();
        if (tools != null) {
            named.add("--grant-tool");
        }
        if (patterns != null) {
            named.add("--grant-pattern");
        }
        if (access != null) {
            named.add("--grant-access");
        }
        return named;
    }

    /**
     * Returns what they grant.
     *
     * @return The grant of each service, or {@code null} when none was typed.
     * @throws IllegalArgumentException For one that names no service or no value of its kind.
     */
    @Nullable Map<String, ToolRelease> grants() {
        if (named().isEmpty()) {
            return null;
        }
        final Map<String, Map<String, Object>> members = new LinkedHashMap<>();
        each("--grant-tool", tools, (service, name) -> add(members, service, "tools", name));
        each(
                "--grant-pattern",
                patterns,
                (service, regex) -> add(members, service, "patterns", regex));
        each(
                "--grant-access",
                access,
                (service, word) -> {
                    if (ToolRelease.Access.named(word).isEmpty()) {
                        throw new IllegalArgumentException(
                                "--grant-access takes read or write, not "
                                        + TerminalText.line(word));
                    }
                    if (of(members, service).put("access", word) != null) {
                        throw new IllegalArgumentException(
                                "--grant-access names "
                                        + TerminalText.line(service)
                                        + " twice; give one of read and write");
                    }
                });
        final Map<String, ToolRelease> grants = new LinkedHashMap<>();
        members.forEach(
                (service, document) -> {
                    try {
                        grants.put(service, ToolRelease.of(document));
                    } catch (IllegalArgumentException ex) {
                        throw new IllegalArgumentException(
                                "the grant for "
                                        + TerminalText.line(service)
                                        + " cannot be taken: "
                                        + TerminalText.line(String.valueOf(ex.getMessage())),
                                ex);
                    }
                });
        return grants;
    }

    private static Map<String, Object> of(
            final Map<String, Map<String, Object>> members, final String service) {
        return members.computeIfAbsent(service, none -> new LinkedHashMap<>());
    }

    private static void add(
            final Map<String, Map<String, Object>> members,
            final String service,
            final String member,
            final String value) {
        final List<Object> values = new ArrayList<>();
        if (of(members, service).get(member) instanceof List<?> kept) {
            values.addAll(kept);
        }
        values.add(value);
        of(members, service).put(member, values);
    }

    private static void each(
            final String option,
            final @Nullable List<String> typed,
            final java.util.function.BiConsumer<String, String> taken) {
        if (typed == null) {
            return;
        }
        for (final String one : typed) {
            final int at = one.indexOf('=');
            if (at < 1 || at == one.length() - 1) {
                throw new IllegalArgumentException(
                        option + " takes <service>=<value>, not " + TerminalText.line(one));
            }
            taken.accept(one.substring(0, at), one.substring(at + 1));
        }
    }
}
