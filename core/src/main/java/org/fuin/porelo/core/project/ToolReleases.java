package org.fuin.porelo.core.project;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * What a project's file releases to the tasks of the project.
 *
 * @param names Every name a grant may name: the services the file signs for and the MCP servers
 *     outside of Porelo it lists.
 * @param releases What of each of them a task may be granted; one without an entry releases
 *     nothing.
 */
public record ToolReleases(Set<String> names, Map<String, ToolRelease> releases) {

    /** Copies both, the releases in the order written. */
    public ToolReleases {
        names = Set.copyOf(names);
        releases = Collections.unmodifiableMap(new LinkedHashMap<>(releases));
    }
}
