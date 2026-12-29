package org.fuin.porelo.ecosystem.api;

import java.util.List;

/**
 * What a plugin recognized in a directory.
 *
 * @param kind The kind of project.
 * @param findings The values it recognized.
 * @param tools The tools the project needs, as far as they are known without a lookup.
 * @param unplaced What it read and can place in no part.
 */
public record Detection(
        ProjectKind kind, List<Finding> findings, List<Tool> tools, List<Unplaced> unplaced) {

    /**
     * Constructor.
     *
     * @throws IllegalArgumentException When a tool names a finding that is not among these.
     */
    public Detection {
        findings = List.copyOf(findings);
        tools = List.copyOf(tools);
        unplaced = List.copyOf(unplaced);
        Tool.check(tools, findings);
    }
}
