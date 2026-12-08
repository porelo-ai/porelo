package org.fuin.porelo.app.task;

import java.util.Objects;
import org.fuin.porelo.agent.api.InstalledAgents;

/**
 * What a start's agent-side check reads: the repository settled and the agents installed, open for
 * the start.
 *
 * @param settled The repository settled, with the project and the request as they stand.
 * @param agents The installed agents, which the start closes.
 */
record AgentsOpen(RepositorySettled settled, InstalledAgents agents) {

    /** Refuses a missing part. */
    AgentsOpen {
        Objects.requireNonNull(settled, "settled");
        Objects.requireNonNull(agents, "agents");
    }
}
