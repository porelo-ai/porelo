package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.app.MachineFolders;
import org.fuin.porelo.app.PersonsClientPort;
import org.fuin.porelo.app.Tightening;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * The daemon's methods for this machine itself.
 *
 * <p>One class per area, so a change to one area's methods is a change to its own file; {@link
 * PoreloDaemon} only says which areas there are.
 */
final class MachineMethods {

    private MachineMethods() {}

    /**
     * Registers this area's methods.
     *
     * @param server Where.
     * @param context The machine.
     * @param inventory The daemon's one task inventory.
     * @param control The daemon's one task control.
     */
    @SuppressWarnings("unused")
    static void register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control) {
        TypedMethods.register(
                server,
                MachineRequests.DOCTOR,
                Allowed.OWNER,
                (caller, request, replies) -> {
                    // The same probes the CLI prints, through the same object, so a machine cannot
                    // be called ready here and unready there.
                    final var result = new org.fuin.porelo.app.MachineReadiness(context).assess();
                    final java.util.List<org.fuin.porelo.app.vault.Probe> found = result.probes();
                    replies.last(
                            Map.of(
                                    "probes",
                                    found.stream()
                                            .map(
                                                    probe ->
                                                            Map.of(
                                                                    "name",
                                                                    probe.name(),
                                                                    "state",
                                                                    probe.state().name(),
                                                                    "detail",
                                                                    probe.detail(),
                                                                    "action",
                                                                    probe.action() == null
                                                                            ? ""
                                                                            : probe.action()))
                                            .toList(),
                                    "ready",
                                    result.ready()));
                });

        registerNode(server, context, () -> PersonsClientPort.of(context.paths()));

        TypedMethods.register(
                server,
                MachineRequests.PROCESS,
                Allowed.OWNER,
                (caller, request, replies) -> {
                    // Asked of the daemon: it is not dumpable, so /proc/<pid>/exe is root's to
                    // read, while a process always reads its own.
                    replies.last(
                            Map.of(
                                    "pid",
                                    ProcessHandle.current().pid(),
                                    "executable",
                                    executable()));
                });

        TypedMethods.register(
                server,
                MachineRequests.LIMITS,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> {
                    final org.fuin.porelo.wire.LimitFactors limits = context.limits();
                    replies.last(
                            Map.of(
                                    "line", limits.line(),
                                    "services", limits.services().doubleValue(),
                                    "machines", limits.machines().doubleValue(),
                                    "polling", limits.polling().doubleValue(),
                                    "retries", limits.retries().doubleValue()));
                });

        TypedMethods.register(
                server,
                MachineRequests.ACCOUNT_SETTINGS,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> {
                    final org.fuin.porelo.app.kernel.AccountConfig account = context.account();
                    replies.last(
                            Map.of(
                                    "certificateDays", account.certificateDays(),
                                    "cardDays", account.cardDays(),
                                    "renewNoticeDays", account.renewNoticeDays(),
                                    "askedAboutDays", account.askedAboutDays(),
                                    "keptDays", account.keptDays(),
                                    "checkouts",
                                            org.fuin.porelo.app.model.MadeCheckouts.folder(context)
                                                    .toString()));
                });

        TypedMethods.register(
                server,
                MachineRequests.INSTALLATION,
                Allowed.OWNER,
                (caller, request, replies) -> {
                    // The same reader the CLI prints, so the two cannot answer one machine apart.
                    final org.fuin.porelo.app.model.MachineInstallation.Answer answer;
                    try {
                        answer = org.fuin.porelo.app.model.MachineInstallation.of(context).read();
                    } catch (final org.fuin.porelo.app.model.MachineInstallation.Unread ex) {
                        throw new VarlinkException(
                                INTERFACE + ".InstallationUnread",
                                Map.of("reason", ex.getMessage()));
                    }
                    replies.last(answer.json());
                });

        registerTighten(server, context);
        registerFolders(server, context);
        McpMethods.register(server);
    }

    /**
     * Registers {@code Node}.
     *
     * @param server Where.
     * @param context The machine.
     * @param port The person's client port, read anew for each call, so a record written or removed
     *     while the daemon runs is seen.
     */
    static void registerNode(
            final VarlinkServer server,
            final PoreloContext context,
            final Supplier<PersonsClientPort> port) {
        TypedMethods.register(
                server,
                MachineRequests.NODE,
                Allowed.OWNER,
                (caller, request, replies) -> {
                    // Minted on first ask and kept. A client cannot work this out: a hostname has
                    // many spellings and a forwarded socket looks nothing like your own tunnel to
                    // the same place, so the same node can sit twice in a list of machines and
                    // deliver every clearance question twice.
                    final Map<String, Object> node = new LinkedHashMap<>();
                    node.put(
                            "id",
                            org.fuin.porelo.app.NodeIdentity.of(
                                    context.paths().nodeIdFile(), context.limits()));
                    node.putAll(port.get().json());
                    replies.last(node);
                });
    }

    /** One reading of a folder, which may be refused. */
    @FunctionalInterface
    private interface FolderReading {
        Map<String, Object> read() throws MachineFolders.Refused, IOException;
    }

    /**
     * Registers {@code Folder} and {@code Checkout}.
     *
     * @param server Where.
     * @param context The machine.
     */
    private static void registerFolders(final VarlinkServer server, final PoreloContext context) {
        TypedMethods.register(
                server,
                MachineRequests.FOLDER,
                Allowed.OWNER,
                (caller, request, replies) ->
                        replies.last(
                                read(
                                        () ->
                                                MachineFolders.list(
                                                        context.paths().xdg().home(), request))));
        TypedMethods.register(
                server,
                MachineRequests.CHECKOUT,
                Allowed.OWNER,
                (caller, request, replies) ->
                        replies.last(
                                read(
                                        () ->
                                                MachineFolders.checkout(
                                                        context.runner(),
                                                        Path.of(request.path())))));
    }

    private static Map<String, Object> read(final FolderReading reading) {
        try {
            return reading.read();
        } catch (final MachineFolders.Refused ex) {
            throw new VarlinkException(INTERFACE + ".FolderRefused", ex.asMap());
        } catch (final IOException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of("message", FileFailure.said("the folder cannot be read", ex)));
        }
    }

    /**
     * Registers {@code Tighten}, answered by what {@code porelo tighten} runs.
     *
     * @param server Where.
     * @param context The machine.
     */
    private static void registerTighten(final VarlinkServer server, final PoreloContext context) {
        TypedMethods.register(
                server,
                MachineRequests.TIGHTEN,
                Allowed.OWNER,
                (caller, request, replies) -> {
                    final Tightening.Outcome outcome;
                    try {
                        outcome = Tightening.of(context.paths().xdg(), request.dryRun());
                    } catch (final IOException ex) {
                        throw new VarlinkException(
                                INTERFACE + ".Failed",
                                Map.of("message", FileFailure.said("cannot look through it", ex)));
                    }
                    replies.last(
                            Map.of(
                                    "found",
                                    outcome.found(),
                                    "changes",
                                    outcome.changes().stream()
                                            .map(
                                                    change ->
                                                            Map.of(
                                                                    "path",
                                                                    change.path().toString(),
                                                                    "from",
                                                                    change.from(),
                                                                    "to",
                                                                    change.to()))
                                            .toList(),
                                    "left",
                                    outcome.left().stream()
                                            .map(
                                                    left ->
                                                            Map.of(
                                                                    "path",
                                                                    left.path().toString(),
                                                                    "reason",
                                                                    left.reason().name()))
                                            .toList()));
                });
    }

    private static String executable() {
        try {
            return java.nio.file.Files.readSymbolicLink(java.nio.file.Path.of("/proc/self/exe"))
                    .toString();
        } catch (java.io.IOException ex) {
            throw new org.fuin.porelo.wire.varlink.VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            FileFailure.said("this daemon's own executable cannot be read", ex)));
        }
    }
}
