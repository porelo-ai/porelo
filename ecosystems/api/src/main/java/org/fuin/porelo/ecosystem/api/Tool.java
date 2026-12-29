package org.fuin.porelo.ecosystem.api;

import java.util.List;

/**
 * A tool the project needs in a task. {@code failure} alone says whether something is wrong, and
 * {@code version} alone which version the task gets: one that is not known is no failure by itself.
 *
 * @param key Its name for programs, such as {@code node}; one tool in two versions is two entries
 *     of the same key.
 * @param name Its name for a person, such as "Node".
 * @param version The version a task gets, as a person calls it, or "" when none is known.
 * @param failure Why it is not set up, or why what was asked may not be met, or "" when nothing is
 *     wrong. A version only {@link Ecosystem#resolve} can choose is said here by {@link
 *     Ecosystem#detect} as not looked up.
 * @param asks What the project asks of it, one for each place; empty when none does.
 * @param findings The keys of the findings in the same answer that set it up, so that Porelo knows
 *     which tool lost a value it does not take; empty when it needs none.
 */
public record Tool(
        String key,
        String name,
        String version,
        String failure,
        List<ToolAsk> asks,
        List<String> findings) {

    /**
     * Constructor.
     *
     * @throws IllegalArgumentException Without a key or a name, or with a blank finding's key.
     */
    public Tool {
        if (key.isBlank() || name.isBlank()) {
            throw new IllegalArgumentException("a tool needs a key and a name");
        }
        asks = List.copyOf(asks);
        findings = List.copyOf(findings);
        if (findings.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("tool '" + key + "' names a finding without a key");
        }
    }

    /** Refuses a tool that names a finding its answer does not hold. */
    static void check(final List<Tool> tools, final List<Finding> findings) {
        for (final Tool tool : tools) {
            for (final String named : tool.findings()) {
                if (findings.stream().noneMatch(each -> each.key().equals(named))) {
                    throw new IllegalArgumentException(
                            "tool '"
                                    + tool.key()
                                    + "' names the finding '"
                                    + named
                                    + "', which is not there");
                }
            }
        }
    }
}
