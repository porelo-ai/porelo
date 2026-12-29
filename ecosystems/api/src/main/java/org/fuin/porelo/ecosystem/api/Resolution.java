package org.fuin.porelo.ecosystem.api;

import java.util.List;

/**
 * What a plugin looked up, which replaces what its {@link Detection} said of both.
 *
 * @param findings The findings with exact versions; empty means none.
 * @param tools The tools with the versions chosen.
 */
public record Resolution(List<Finding> findings, List<Tool> tools) {

    /**
     * Constructor.
     *
     * @throws IllegalArgumentException When a tool names a finding that is not among these.
     */
    public Resolution {
        findings = List.copyOf(findings);
        tools = List.copyOf(tools);
        Tool.check(tools, findings);
    }
}
