package org.fuin.porelo.daemon;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.app.model.TaskInventory;

/**
 * Builds the rows the daemon answers with: providers, artifacts, vault slots, destinations,
 * projects and hosts, each as a map in the contract's shape.
 */
final class WireRows {

    private WireRows() {}

    /**
     * Returns hosts and their origins as a client reads them.
     *
     * @param origins Host to origin.
     * @return One entry per host, in the order they were granted.
     */
    static List<Map<String, Object>> hosts(Map<String, String> origins) {
        return origins.entrySet().stream()
                .map(
                        entry ->
                                Map.<String, Object>of(
                                        "host", entry.getKey(), "origin", entry.getValue()))
                .toList();
    }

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
        return org.fuin.porelo.wire.Json.write(sent);
    }

    /**
     * Turns a call's parameters into a launch request.
     *
     * <p>Only what the caller named is taken; everything else keeps the value the record was
     * declared with, so the CLI's defaults stay the only defaults. Restating them here would be a
     * second place for them to drift.
     *
     * @param parameters The call's parameters.
     * @return What to start.
     */
    /**
     * Returns one install artifact as plain values.
     *
     * @param artifact What the agent declares.
     * @return The artifact, with {@code null} as "" so every encoding can carry it.
     */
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

    static Map<String, Object> artifact(org.fuin.porelo.agent.api.InstallArtifact artifact) {
        final Map<String, Object> row = new LinkedHashMap<>();
        row.put("url", artifact.url());
        row.put("sha256", artifact.sha256() == null ? "" : artifact.sha256());
        row.put("target", artifact.target());
        row.put("unverified", artifact.unverified());
        row.put("reason", artifact.reason() == null ? "" : artifact.reason());
        row.put("owner", artifact.owner().word());
        return row;
    }

    /**
     * Renders a keyslot for the wire.
     *
     * <p>{@code self} is the one field the vault does not know: it is about this session, not about
     * the file. It is true for the slot whose share is the one currently held here, which is what
     * lets a list mark "this device".
     *
     * @param slot The slot.
     * @param context The machine.
     * @return The object an interface reads.
     */
    static Map<String, Object> slotAsMap(
            org.fuin.porelo.vault.Keyslot slot, PoreloContext context) {
        final java.util.Optional<byte[]> held =
                context.vault().isHostVault()
                        ? context.hostVault().held()
                        : org.fuin.porelo.app.base.VaultShare.held(context.paths());
        final boolean self;
        try {
            self =
                    !slot.recovery()
                            && held.isPresent()
                            && context.vault().takes(slot.id(), held.get());
        } finally {
            held.ifPresent(share -> java.util.Arrays.fill(share, (byte) 0));
        }
        return Map.of(
                "id",
                slot.id(),
                "name",
                slot.name(),
                "storage",
                slot.storage(),
                "enrolled",
                slot.enrolled(),
                "lastUsed",
                slot.lastUsed(),
                "self",
                self,
                "recovery",
                slot.recovery());
    }

    static List<Map<String, Object>> destinations(PoreloContext context) {
        final java.util.Set<String> seen = new java.util.HashSet<>();
        return org.fuin.porelo.app.base.Destination.declared(context.paths().xdg().data()).stream()
                .map(
                        declared ->
                                destinationRow(
                                        declared.destination(),
                                        declared.file(),
                                        declared.packaged(),
                                        seen.add(declared.destination().name())))
                .toList();
    }

    static Map<String, Object> destinationRow(
            org.fuin.porelo.app.base.Destination destination,
            java.nio.file.Path file,
            boolean packaged,
            boolean inForce) {
        final Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", destination.name());
        row.put("label", destination.label());
        row.put("upstream", destination.upstream());
        row.put("authHeader", destination.authHeader());
        row.put("authPrefix", destination.authPrefix());
        row.put("authQuery", destination.authQuery() == null ? "" : destination.authQuery());
        row.put("file", file.toString());
        row.put("packaged", packaged);
        row.put("inForce", inForce);
        return row;
    }

    /**
     * Reads a string parameter, treating a missing one as empty.
     *
     * <p>A client is not this process, so nothing it sends can be assumed to be there or to be of
     * the type this expects. An absent task name reaches {@code TaskControl} as the empty string
     * and is refused there as a name Porelo did not create, which is the same answer the CLI gives.
     *
     * @param parameters What the call carried.
     * @param name Parameter to read.
     * @return Its value, or the empty string.
     */
    /**
     * Returns a project's row, with its conversation when it has one.
     *
     * @param context Where the state is.
     * @param summary The project.
     * @return The row.
     */
    static Map<String, Object> projectRow(
            PoreloContext context,
            ProjectSummary summary,
            org.fuin.porelo.app.organization.ProjectHosts hosts) {
        final Map<String, Object> row = summary.asMap(context.projectReader());
        // Left out where this machine cannot say, never "" for unknown.
        final String host = hosts.of(summary.name());
        if (host != null) {
            row.put("host", host);
        }
        // A carried project not taken here has the host's room; a file that does not read says so.
        final Map<String, Object> messages =
                org.fuin.porelo.app.messaging.Conversations.ofProject(
                        context,
                        summary,
                        org.fuin.porelo.app.model.OrganizationProjects.HOST_FILES);
        if (messages == null) {
            return row;
        }
        final Map<String, Object> with = new LinkedHashMap<>(row);
        with.put("messages", messages);
        return with;
    }
}
