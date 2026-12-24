package org.fuin.porelo.app.task;

import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.agent.api.InstalledAgents;

/**
 * What settling a start's destinations reads.
 *
 * @param agents The installed agents, open for the start.
 * @param declaredOrAdded Each credential the start names, with the destination it is for.
 * @param mcpServers Each MCP server the project names, with its destination.
 */
record DestinationsAsked(
        InstalledAgents agents,
        Map<String, String> declaredOrAdded,
        Map<String, String> mcpServers) {

    /** Refuses a missing part. */
    DestinationsAsked {
        Objects.requireNonNull(agents, "agents");
        Objects.requireNonNull(declaredOrAdded, "declaredOrAdded");
        Objects.requireNonNull(mcpServers, "mcpServers");
    }
}
