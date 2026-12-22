package org.fuin.porelo.daemon;

import java.util.Map;
import org.fuin.porelo.app.model.TaskInventory;

/** Builds the row of a provider the daemon answers with, as a map in the contract's shape. */
final class WireRows {

    private WireRows() {}

    /**
     * Returns what a watcher compares: everything about a task except how long it has been that
     * way.
     *
     * <p>The exit code stays, because a task that was stopped and one that died are different
     * things a fleet view must show apart; the age goes, because it changes on its own.
     *
     * @param task The task.
     * @return A key that changes only when something an operator would want redrawn changes.
     */
    static String withoutAge(TaskInventory.Task task) {
        return withoutAge(task.asMap());
    }

    /**
     * Returns a row as sent, without what changes on its own, so where work landed redraws too.
     *
     * @param row The row a client is sent.
     * @return A key that changes only when something an operator would want redrawn changes.
     */
    static String withoutAge(java.util.Map<String, Object> row) {
        final String state = String.valueOf(row.getOrDefault("state", ""));
        final int code = state.startsWith("Exited (") ? state.indexOf(')') : -1;
        final String settled = code > 0 ? state.substring(0, code + 1) : state.split(" ")[0];
        // State ages and log write times alone would continually redraw an open Watch.
        final java.util.Map<String, Object> sent = new java.util.LinkedHashMap<>(row);
        sent.put("state", settled);
        sent.remove("lastWrote");
        return org.fuin.porelo.contracts.base.Json.write(sent);
    }

    /**
     * Returns one provider as an interface reads it.
     *
     * @param provider The provider.
     * @param stored What the vault holds, by name.
     * @return The row, carrying no credential value.
     */
    static Map<String, Object> provider(
            org.fuin.porelo.agent.api.ProviderDefinition provider,
            Map<String, org.fuin.porelo.vault.VaultEntry> stored) {
        return org.fuin.porelo.app.agents.ProviderInventory.row(provider, stored);
    }
}
