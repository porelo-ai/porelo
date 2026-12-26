package org.fuin.porelo.app.task;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.account.PackagesNeed;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.app.taskstate.TaskWiring;
import org.jspecify.annotations.Nullable;

/**
 * What wiring a start's broker made.
 *
 * @param taskWiring Where the task reaches its gate and its mailbox.
 * @param environmentCache The container's environment so far, to be filled by the steps after.
 * @param serving The provider the agent is served by, or {@code null}.
 * @param domains The hosts the task may reach.
 * @param origins Where each of them came from.
 * @param mcp The task's MCP endpoint, or {@code null} when its project allows none.
 * @param plumbing The credential broker, or {@code null} when none was asked for.
 * @param repositories The package repositories the task's broker is to serve, each with the
 *     credential that reads it.
 */
record BrokerWired(
        TaskWiring taskWiring,
        Map<String, String> environmentCache,
        @Nullable SelectedProvider serving,
        List<String> domains,
        Map<String, String> origins,
        McpWiring.@Nullable Endpoint mcp,
        CredentialWiring.@Nullable CredentialPlumbing plumbing,
        List<PackagesNeed.Resolved> repositories) {

    /** Refuses a missing part. */
    BrokerWired {
        Objects.requireNonNull(taskWiring, "taskWiring");
        Objects.requireNonNull(environmentCache, "environmentCache");
        Objects.requireNonNull(domains, "domains");
        Objects.requireNonNull(origins, "origins");
        Objects.requireNonNull(repositories, "repositories");
    }

    /**
     * Lists the parts, naming the environment's keys and never a value: it holds the phantom token
     * the broker gave.
     */
    @Override
    public String toString() {
        return "BrokerWired[taskWiring="
                + taskWiring
                + ", environmentKeys="
                + new java.util.TreeSet<>(environmentCache.keySet())
                + ", serving="
                + serving
                + ", domains="
                + domains
                + ", origins="
                + origins
                + ", mcp="
                + mcp
                + ", plumbing="
                + plumbing
                + ", repositories="
                + repositories.stream().map(each -> each.repository().name()).toList()
                + "]";
    }
}
