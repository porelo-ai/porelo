package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.TaskRequestMapper.key;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.clearance.ClearanceService;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.wire.varlink.TasksContract;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * Entry point of the {@code porelod} binary: the domain over a unix socket, for an interface that
 * never shells out to the CLI.
 *
 * <p><strong>A socket, never a port.</strong> The socket is the only entry point, which makes
 * remote access a tunnelling problem rather than an authentication problem - there is no listener
 * on any interface to authenticate against in the first place. The filesystem decides who may
 * connect: the socket is owner-only, so another account on the same machine is refused by the
 * kernel rather than by a check this had to remember to write.
 *
 * <p><strong>Varlink, because the agent contract already speaks it.</strong> Porelo drives every
 * agent over varlink, so the protocol, its client, its server and its streaming replies are already
 * built and already tested here. Introducing a second protocol for the same kind of local IPC would
 * be two things to get right instead of one.
 *
 * <p><strong>The daemon is not a task's parent.</strong> It starts nothing and owns nothing: task
 * containers belong to the container runtime and their helpers are their own processes, recorded in
 * each task's state directory. Killing this leaves every running task exactly where it was, which
 * is what makes restarting it safe.
 */
public final class PoreloDaemon {

    /**
     * Varlink interface this serves.
     *
     * <p>The trailing digit is the compatibility promise and is not decoration - it is varlink's
     * own convention, and {@code org.fuin.porelo.Clearance1} already follows it. Within one number
     * the interface only ever grows: methods, optional parameters and reply fields may be added,
     * and nothing that exists may be removed, renamed, retyped or made to mean something else. A
     * change that cannot be made that way gets the next number and is served <em>beside</em> this
     * one, so a client built against either keeps working while a fleet is upgraded piecemeal.
     *
     * <p>{@code GetInfo} lists what a daemon offers, so a client picks the newest name it
     * understands rather than comparing version numbers. The rest is per-method: calling something
     * an older daemon does not have answers {@code MethodNotFound}, which lets an interface disable
     * one feature instead of refusing to connect.
     */
    public static final String INTERFACE = TasksContract.INTERFACE;

    /** Name of the socket inside Porelo's runtime directory. */
    public static final String SOCKET = "porelod.sock";

    /** The holder's name in each record of a feature the daemon holds. */
    static final String HOLDER = "porelod";

    /** How often a watch looks for a change. */
    static final java.time.Duration WATCH_INTERVAL = java.time.Duration.ofMillis(500);

    /**
     * How often a project scan is repeated, and deliberately slower than {@link #WATCH_INTERVAL}.
     *
     * <p>A scan runs {@code podman} and reads the gate's refs for every project, so half a second
     * would spend subprocesses continuously on answers that change on human timescales - a project
     * created, a push arriving at the gate, an environment prepared. The contract names the one
     * place where latency costs something real, and it is {@code Prompts} rather than this: work
     * waiting at the gate has no deadline and sitting there for days is not a failure.
     */
    static final java.time.Duration PROJECT_WATCH_INTERVAL = java.time.Duration.ofSeconds(3);

    /** How long a prompt stream waits before looking for newly started tasks. */
    static final java.time.Duration PROMPT_INTERVAL = java.time.Duration.ofMillis(500);

    /** How often a tail looks for new lines. */
    static final java.time.Duration TAIL_INTERVAL = java.time.Duration.ofMillis(200);

    /**
     * Returns how often a watch looks for a change.
     *
     * @param limits The factors.
     * @return {@link #WATCH_INTERVAL} under {@code polling}.
     */
    static java.time.Duration watchInterval(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.polling(WATCH_INTERVAL);
    }

    /**
     * Returns how often a project scan is repeated.
     *
     * @param limits The factors.
     * @return {@link #PROJECT_WATCH_INTERVAL} under {@code polling}.
     */
    static java.time.Duration projectWatchInterval(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.polling(PROJECT_WATCH_INTERVAL);
    }

    /**
     * Returns how long a prompt stream waits before looking for newly started tasks.
     *
     * @param limits The factors.
     * @return {@link #PROMPT_INTERVAL} under {@code polling}.
     */
    static java.time.Duration promptInterval(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.polling(PROMPT_INTERVAL);
    }

    /**
     * Returns how often a tail looks for new lines.
     *
     * @param limits The factors.
     * @return {@link #TAIL_INTERVAL} under {@code polling}.
     */
    static java.time.Duration tailInterval(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.polling(TAIL_INTERVAL);
    }

    /**
     * Returns how often the talk stream looks for new record lines.
     *
     * @param limits The factors.
     * @return {@link #TALK_INTERVAL} under {@code polling}.
     */
    static java.time.Duration talkInterval(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.polling(TALK_INTERVAL);
    }

    private PoreloDaemon() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns a server offering the calls, bound to the given socket.
     *
     * <p>Separate from {@link #main(String[])} so a test can drive the real thing over a real
     * socket rather than a stand-in: what matters about this is the wire, and a mock of the wire
     * proves nothing about it.
     *
     * @param context Where podman and the paths come from.
     * @param socket Where to bind.
     * @return The server, not yet running.
     */
    public static VarlinkServer serving(PoreloContext supplied, Path socket) {
        return serving(supplied, socket, org.fuin.porelo.core.process.SocketPeer::read);
    }

    /** Serves the same methods with an injectable kernel peer check. */
    public static VarlinkServer serving(
            PoreloContext supplied, Path socket, VarlinkServer.PeerReader peers) {
        return serving(supplied, socket, peers, null);
    }

    private static VarlinkServer serving(
            PoreloContext supplied,
            Path socket,
            VarlinkServer.PeerReader peers,
            org.fuin.porelo.app.vault.@Nullable AgentSignInRuns suppliedSignIns) {
        return serving(
                supplied,
                socket,
                peers,
                suppliedSignIns,
                new ReadingSweep(supplied.limits().polling(ReadingSweep.EVERY)));
    }

    /**
     * Serves the methods, their kept readings released by the sweep given, which the server's close
     * stops, and which is stopped at once when the server cannot be made.
     *
     * @param supplied Where podman and the paths come from.
     * @param socket Where to bind.
     * @param peers The kernel peer check.
     * @param suppliedSignIns The sign-in registry, or {@code null} for the context's own.
     * @param sweep What releases the kept readings once their keep time has passed.
     * @return The server, not yet running.
     */
    static VarlinkServer serving(
            PoreloContext supplied,
            Path socket,
            VarlinkServer.PeerReader peers,
            org.fuin.porelo.app.vault.@Nullable AgentSignInRuns suppliedSignIns,
            ReadingSweep sweep) {
        return serving(supplied, socket, peers, suppliedSignIns, sweep, null);
    }

    /**
     * Serves the methods over the daemon's one set of the review's parts.
     *
     * @param supplied Where podman and the paths come from.
     * @param socket Where to bind.
     * @param peers The kernel peer check.
     * @param suppliedSignIns The sign-in registry, or {@code null} for the context's own.
     * @param sweep What releases the kept readings once their keep time has passed.
     * @param reviews The review's parts, or {@code null} for a set of this server's own.
     * @return The server, not yet running.
     */
    static VarlinkServer serving(
            PoreloContext supplied,
            Path socket,
            VarlinkServer.PeerReader peers,
            org.fuin.porelo.app.vault.@Nullable AgentSignInRuns suppliedSignIns,
            ReadingSweep sweep,
            @Nullable ReviewParts reviews) {
        return serving(supplied, socket, peers, null, suppliedSignIns, sweep, reviews);
    }

    /**
     * Serves the methods to the owner the daemon's start read, or, without one, to the account that
     * owns the socket's directory.
     *
     * @param supplied Where podman and the paths come from.
     * @param socket Where to bind.
     * @param peers The kernel peer check.
     * @param caller The owner, read once at the daemon's start, or {@code null} for the socket
     *     directory's owner.
     * @param suppliedSignIns The sign-in registry, or {@code null} for the context's own.
     * @param sweep What releases the kept readings once their keep time has passed.
     * @param reviews The review's parts, or {@code null} for a set of this server's own.
     * @return The server, not yet running.
     */
    static VarlinkServer serving(
            PoreloContext supplied,
            Path socket,
            VarlinkServer.PeerReader peers,
            org.fuin.porelo.wire.varlink.Caller.@Nullable Owner caller,
            org.fuin.porelo.app.vault.@Nullable AgentSignInRuns suppliedSignIns,
            ReadingSweep sweep,
            @Nullable ReviewParts reviews) {
        return serving(supplied, socket, peers, caller, suppliedSignIns, sweep, reviews, null);
    }

    /**
     * Serves the methods with the agents given, which a test or the daemon's start fills.
     *
     * @param supplied Where podman and the paths come from.
     * @param socket Where to bind.
     * @param known The agents the server knows between its calls.
     * @return The server, not yet running.
     */
    static VarlinkServer servingKnown(
            PoreloContext supplied, Path socket, org.fuin.porelo.app.agents.KnownAgents known) {
        return serving(
                supplied,
                socket,
                org.fuin.porelo.core.process.SocketPeer::read,
                null,
                null,
                new ReadingSweep(supplied.limits().polling(ReadingSweep.EVERY)),
                null,
                known);
    }

    /**
     * Serves the methods as {@link #serving(PoreloContext, Path, VarlinkServer.PeerReader,
     * org.fuin.porelo.wire.varlink.Caller.Owner, org.fuin.porelo.app.vault.AgentSignInRuns,
     * ReadingSweep, ReviewParts)} does, with the agents given.
     *
     * @param supplied Where podman and the paths come from.
     * @param socket Where to bind.
     * @param peers The kernel peer check.
     * @param caller The owner, read once at the daemon's start, or {@code null} for the socket
     *     directory's owner.
     * @param suppliedSignIns The sign-in registry, or {@code null} for the context's own.
     * @param sweep What releases the kept readings once their keep time has passed.
     * @param reviews The review's parts, or {@code null} for a set of this server's own.
     * @param known The agents the server knows between its calls, or {@code null} for its own,
     *     which its first call fills.
     * @return The server, not yet running.
     */
    static VarlinkServer serving(
            PoreloContext supplied,
            Path socket,
            VarlinkServer.PeerReader peers,
            org.fuin.porelo.wire.varlink.Caller.@Nullable Owner caller,
            org.fuin.porelo.app.vault.@Nullable AgentSignInRuns suppliedSignIns,
            ReadingSweep sweep,
            @Nullable ReviewParts reviews,
            org.fuin.porelo.app.agents.@Nullable KnownAgents known) {
        // A server that cannot be made, its socket taken or a method that fails to register,
        // leaves no sweep on the shared timer for the life of the process; an Error neither.
        boolean served = false;
        try {
            final VarlinkServer server =
                    made(supplied, socket, peers, caller, suppliedSignIns, sweep, reviews, known);
            served = true;
            return server;
        } finally {
            if (!served) {
                sweep.close();
            }
        }
    }

    private static VarlinkServer made(
            PoreloContext supplied,
            Path socket,
            VarlinkServer.PeerReader peers,
            org.fuin.porelo.wire.varlink.Caller.@Nullable Owner caller,
            org.fuin.porelo.app.vault.@Nullable AgentSignInRuns suppliedSignIns,
            ReadingSweep sweep,
            @Nullable ReviewParts reviews,
            org.fuin.porelo.app.agents.@Nullable KnownAgents known) {
        final PoreloContext context =
                supplied.hostVault() instanceof org.fuin.porelo.app.base.HostVaultOwner
                        ? supplied
                        : ownedContext(supplied);
        final org.fuin.porelo.app.base.HostVaultOwner owner =
                (org.fuin.porelo.app.base.HostVaultOwner) context.hostVault();
        // Where a log's file store is probed for a birth time: directories of the daemon's own, on
        // the stores of the logs, which no task mounts.
        LogIdentity.probingIn(
                context.paths().xdg().state().resolve("birth-probe"),
                context.paths().xdg().runtime().resolve("birth-probe"));
        final VarlinkServer server =
                (caller == null
                                ? new DaemonSocket(socket, peers, sweep, owner)
                                : new DaemonSocket(
                                        socket,
                                        new org.fuin.porelo.wire.varlink.PeerCallerSource(
                                                peers, caller),
                                        sweep,
                                        owner))
                        .describedBy(ownDescription())
                        .reporting(org.fuin.porelo.app.cli.PoreloVersion.version());
        // One for the daemon's life: what it derives about waiting for a person is read at a pace
        // that is cheap only when the same instance is asked again.
        final TaskInventory inventory = TaskInventory.deriving(context);

        // Stop and Remove come from TaskControl, which is what 'porelo task stop' and 'porelo task
        // remove' render. The refusals are the reason that matters: one that exists in the CLI and
        // not here would be a task removed, over this socket, with work in it.
        final TaskControl control = new TaskControl(context);

        // Streaming: A client that polls lags a prompt that expires, which is why these exist at
        // all. Each ends when its client goes away: it asks between its waits whether the client is
        // still there. Sending to a closed connection used to be the only sign, so a stream with no
        // news ran for the daemon's life after its client had reconnected.

        register(
                server,
                context,
                inventory,
                control,
                suppliedSignIns == null
                        ? org.fuin.porelo.app.vault.AgentSignInRuns.of(context)
                        : suppliedSignIns,
                sweep,
                reviews == null
                        ? ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns())
                        : reviews,
                caller != null ? caller : directoryOwner(socket),
                known == null ? new org.fuin.porelo.app.agents.KnownAgents(context) : known);
        return server;
    }

    /**
     * Registers every area's methods on a server: the person's socket takes them all, a task's MCP
     * socket only those its project's file allows ({@link McpTaskSockets}).
     *
     * <p>Each method names the kinds of caller it answers: {@link
     * org.fuin.porelo.wire.varlink.Allowed#OWNER_OR_TASK} where the interface description marks it
     * {@code x-mcp: true}, {@link org.fuin.porelo.wire.varlink.Allowed#OWNER} for every other one.
     * That is the kind gate alone, never what a task may reach: the person's socket names every
     * caller it lets through the owner, and a task's socket holds each call to the project's file
     * and the task's own, as {@link McpTaskSockets} says. Every method is registered in the form
     * that is handed its caller, the one the server established for each call.
     *
     * @param server Where.
     * @param context The machine.
     * @param inventory The one task inventory.
     * @param control The one task control.
     * @param signIns The daemon's one sign-in registry.
     * @param sweep What releases this server's kept readings once their keep time has passed.
     * @param reviews The daemon's one set of the review's parts.
     * @param bringingBack The person, on the person's server, which brings back what a restart of
     *     the host interrupted as theirs; {@code null} on a task's own socket, which does not.
     */
    static void register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReadingSweep sweep,
            ReviewParts reviews,
            org.fuin.porelo.wire.varlink.Caller.@Nullable Owner bringingBack) {
        // A task's socket answers no Agents call, so its own is never filled.
        register(
                server,
                context,
                inventory,
                control,
                signIns,
                sweep,
                reviews,
                bringingBack,
                new org.fuin.porelo.app.agents.KnownAgents(context));
    }

    /**
     * Registers every area's methods, as {@link #register(VarlinkServer, PoreloContext,
     * TaskInventory, TaskControl, org.fuin.porelo.app.vault.AgentSignInRuns, ReadingSweep,
     * ReviewParts, org.fuin.porelo.wire.varlink.Caller.Owner)} does, with the agents given.
     *
     * @param server Where.
     * @param context The machine.
     * @param inventory The one task inventory.
     * @param control The one task control.
     * @param signIns The daemon's one sign-in registry.
     * @param sweep What releases this server's kept readings once their keep time has passed.
     * @param reviews The daemon's one set of the review's parts.
     * @param bringingBack The person, on the person's server; {@code null} on a task's own socket.
     * @param known The agents the server knows between its calls.
     */
    static void register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReadingSweep sweep,
            ReviewParts reviews,
            org.fuin.porelo.wire.varlink.Caller.@Nullable Owner bringingBack,
            org.fuin.porelo.app.agents.KnownAgents known) {
        // Each area registers its own methods, from its own file.
        TaskMethods.register(
                server, context, inventory, control, signIns, sweep, reviews, bringingBack);
        ProjectMethods.register(server, context, inventory, control, sweep);
        EgressMethods.register(server, context, inventory, control);
        VaultMethods.register(server, context, inventory, control);
        // The review's parts, the same the command line and a pass by hand use.
        GateMethods.register(
                server,
                context,
                inventory,
                control,
                sweep,
                org.fuin.porelo.app.gate.CommentIntake.Parts.of(context),
                reviews);
        AgentMethods.register(server, context, inventory, control, signIns, known);
        MessagingMethods.register(server, context, inventory, control, sweep);
        MachineMethods.register(server, context, inventory, control);
        EventMethods.register(server, context, inventory, control);
    }

    /**
     * Returns the account a server without an owner read at the daemon's start answers, named as
     * that server names it: by the owner of its socket's directory, which the server checked is
     * this uid's.
     *
     * @param socket The server's socket.
     * @return It, as a caller.
     */
    private static org.fuin.porelo.wire.varlink.Caller.Owner directoryOwner(final Path socket) {
        try {
            return new org.fuin.porelo.wire.varlink.Caller.Owner(
                    java.nio.file.Files.getOwner(
                                    VarlinkServer.directoryOf(socket),
                                    java.nio.file.LinkOption.NOFOLLOW_LINKS)
                            .getName());
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    static PoreloContext ownedContext(PoreloContext context) {
        return context.withHostVault(
                new org.fuin.porelo.app.base.HostVaultOwner(context.vaultEntries()::drop));
    }

    record Watches(
            PoreloContext context,
            org.fuin.porelo.app.project.UpstreamWatch upstream,
            org.fuin.porelo.app.messaging.MessageWatch mail,
            ReviewParts reviews,
            org.fuin.porelo.core.feature.FeatureNeeds needs)
            implements AutoCloseable {
        @Override
        public void close() {
            try {
                mail.close();
                upstream.close();
            } finally {
                try {
                    // After the watch that keeps them: what it holds is let go, nothing new held.
                    needs.close();
                } finally {
                    ((org.fuin.porelo.app.base.HostVaultOwner) context.hostVault()).close();
                }
            }
        }
    }

    static Watches watches(
            PoreloContext supplied, java.time.Duration every, java.time.Duration messages) {
        final PoreloContext context = ownedContext(supplied);
        // The daemon's one run record: the message pass, every socket's Start, Stop and Remove
        // and every release read and change the same runs.
        final ReviewParts reviews =
                ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns());
        // The daemon's one set of feature needs: one hold and one record per feature for this
        // process, whatever needs it, as doc/feature-locks.md says. The kernel lets each go with
        // the process.
        final org.fuin.porelo.core.feature.FeatureNeeds needs =
                new org.fuin.porelo.core.feature.FeatureNeeds(
                        org.fuin.porelo.core.feature.FeatureLocks.system(),
                        HOLDER,
                        PoreloDaemon::said);
        return new Watches(
                context,
                new org.fuin.porelo.app.project.UpstreamWatch(context, every),
                new org.fuin.porelo.app.messaging.MessageWatch(
                        context,
                        messages,
                        org.fuin.porelo.app.gate.TaskReviewReplies.of(context),
                        reviews.intake(),
                        needs),
                reviews,
                needs);
    }

    /** What the daemon says when its runtime has no host to make a scope of its own on. */
    static final String NO_NAMESPACE =
            "porelod: the container runtime has no host role here, so no scope of its own was made"
                    + " for its first call";

    /**
     * Makes the daemon's first podman call in a scope of its own, so that stopping the daemon's
     * unit while it runs does not end the pause process podman starts in it. One that fails is said
     * and stops nothing: what the daemon calls next is made as it is.
     *
     * @param context The machine.
     * @param log Where a failure is said.
     */
    static void firstPodmanCall(final PoreloContext context, final java.io.PrintStream log) {
        try {
            final java.util.Optional<org.fuin.porelo.runtime.container.RuntimeHost> host =
                    context.host();
            if (host.isEmpty()) {
                // A runtime without a host of its own here starts no process on this machine.
                log.println(NO_NAMESPACE);
                log.flush();
                return;
            }
            host.get().startNamespace();
        } catch (RuntimeException ex) {
            log.println("porelod: podman's first call failed: " + ex.getMessage());
            log.flush();
        }
    }

    /**
     * Opens again the per-task socket of every task whose porelo-mcp still runs, which the daemon
     * before this one closed and unlinked when it ended. One task that cannot have its socket back
     * is said here and keeps nothing else from starting.
     *
     * @param taskSockets The sockets, installed already.
     * @param log Where each task acted on is said, one line each.
     */
    static void reopenTaskSockets(final McpTaskSockets taskSockets, final java.io.PrintStream log) {
        final List<String> lines;
        try {
            lines =
                    new org.fuin.porelo.app.task.TaskControl(taskSockets.context())
                            .reopenMcpSockets(taskSockets);
        } catch (RuntimeException ex) {
            log.println(
                    "porelod: the tasks' MCP sockets were not opened again: " + ex.getMessage());
            return;
        }
        lines.forEach(line -> log.println("porelod: " + line));
        log.flush();
    }

    /** The methods a task's own socket alone carries, and only where its project file allows. */
    static final java.util.Set<String> TASK_SOCKET_ONLY =
            java.util.Set.of(org.fuin.porelo.app.task.TaskMethodRights.SIGN_FOR);

    /**
     * Returns the interface description the person's own socket serves: every method but those a
     * task's own socket alone carries, which are not registered there.
     *
     * @return The IDL without them.
     */
    static String ownDescription() {
        String own = description();
        for (final String method : TASK_SOCKET_ONLY) {
            own = own.replaceAll("(?m)(?:^#.*\\R)*^method " + method + "\\(.*\\R", "");
        }
        return own;
    }

    /**
     * Returns the interface description, read from porelo-tasks-contract, which carries it for
     * clients too.
     *
     * <p>A resource rather than a string in this file, so that the contract is a document an
     * interface author can read, diff and be handed - and so that {@link PoreloDaemonTest} can hold
     * it against the methods actually registered here. Missing it is a broken build rather than a
     * daemon that answers {@code InterfaceNotFound}: the description is not optional.
     *
     * @return The IDL.
     */
    public static String description() {
        // One interface on the wire, written in parts: each area's methods, types and errors in a
        // file of its own, so a change to one area's contract is a change to its own file. The
        // order is the list porelo-tasks-contract carries beside them.
        return TasksContract.description();
    }

    /**
     * Returns the project file of the project a request names, refusing a request that names none.
     *
     * <p><strong>A name, not a path.</strong> A client cannot see this machine's filesystem, so it
     * has no path to invent - and which project a call is about must not depend on a directory.
     * Where the file comes from is the machine's answer, and it prefers the one it verified.
     *
     * @param name The project's name, as the request read it; "" when it named none.
     * @param context The machine.
     * @return The project file.
     */
    static Path projectFile(String name, PoreloContext context) {
        if (name.isEmpty()) {
            throw new VarlinkException(INTERFACE + ".ProjectRequired", Map.of());
        }
        try {
            return org.fuin.porelo.app.model.ProjectSource.require(context, name);
        } catch (final org.fuin.porelo.core.project.ProjectException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed", Map.of("message", String.valueOf(ex.getMessage())));
        }
    }

    /**
     * Returns the gate of the project a call names.
     *
     * <p>The project file is a path the caller gives, the way it gives one to the CLI: a gate
     * belongs to a project rather than to a task, and this daemon serves whatever projects the
     * operator has. Reading it fails loudly rather than answering about the wrong gate.
     *
     * @param parameters The call's parameters.
     * @return The gate, initialized.
     */
    /**
     * Returns the pushes waiting at the gate the parameters name that the upstream already has, by
     * name.
     *
     * @param parameters The call's parameters: project, repository.
     * @param context The machine.
     * @return Their names.
     */
    static java.util.Set<String> alreadyUpstream(
            org.fuin.porelo.app.gate.GateNaming named, PoreloContext context) {
        final Project project =
                GateSupport.project(context.projectReader(), projectFile(named.project(), context));
        return GateSupport.alreadyUpstream(
                context, project, GateSupport.repository(project, named.repositoryName()));
    }

    static GitGate gate(Map<String, Object> parameters, PoreloContext context) {
        return gate(org.fuin.porelo.app.gate.GateAddress.from(parameters), context);
    }

    /**
     * Returns the gate a call names, which must hold a mirror.
     *
     * @param named The project, repository and upstream the call names.
     * @param context The machine.
     * @return The gate.
     */
    static GitGate gate(org.fuin.porelo.app.gate.GateNaming named, PoreloContext context) {
        // Only a task's start makes a mirror. A call here only reads or forwards: cloning from the
        // upstream reached out where a host must not, once per repository a view asked about.
        final GitGate gate = opened(named, context);
        GateSupport.held(gate);
        return gate;
    }

    /** Builds the gate a call names, making nothing: its mirror may not be there. */
    static GitGate opened(org.fuin.porelo.app.gate.GateNaming named, PoreloContext context) {
        final Project project =
                GateSupport.project(context.projectReader(), projectFile(named.project(), context));
        // Judged once the project is known: a call naming none is told that.
        final String upstream;
        try {
            upstream = named.upstreamAddress();
        } catch (final org.fuin.porelo.app.base.BadRequest ex) {
            throw TypedMethods.invalid(ex);
        }
        return GateSupport.gate(
                context,
                project,
                GateSupport.repository(project, named.repositoryName()),
                upstream,
                null);
    }

    /**
     * Subscribes to the prompts of every running task that is not already being watched.
     *
     * <p>Rescanned rather than taken once: a task started after a client connected raises prompts
     * too, and a client that had to reconnect to see them would miss exactly the ones that arrive
     * while an agent is doing something new.
     *
     * @param context Where the paths come from.
     * @param inventory What tasks exist.
     * @param events Where events from every task go.
     * @param watching Subscriptions already running, by task name.
     */
    static void subscribe(
            PoreloContext context,
            TaskInventory inventory,
            org.fuin.porelo.clearance.Backlog events,
            Map<String, Thread> watching) {

        watching.entrySet().removeIf(entry -> !entry.getValue().isAlive());
        for (final TaskInventory.Task task : inventory.tasks()) {
            if (!task.running() || watching.containsKey(task.name())) {
                continue;
            }
            final Path socket = clearanceSocket(context, task.name());
            if (socket == null) {
                continue;
            }
            watching.put(
                    task.name(),
                    Thread.ofVirtual()
                            .start(
                                    () -> {
                                        try (VarlinkClient client =
                                                new VarlinkClient(socket, context.limits())) {
                                            client.callMore(
                                                    ClearanceService.INTERFACE + ".Subscribe",
                                                    Map.of(),
                                                    event -> {
                                                        final Map<String, Object> tagged =
                                                                new LinkedHashMap<>(event);
                                                        // Which task it came from: one socket now
                                                        // carries the prompts of every task, and an
                                                        // answer has to go back to the one that
                                                        // asked.
                                                        tagged.put("task", task.name());
                                                        // And what to answer with. The watcher keys
                                                        // its pending decisions by this and the
                                                        // event does not carry it, so a client had
                                                        // to rebuild it from the other fields - a
                                                        // separator away from answering a prompt
                                                        // that does not exist while the task stays
                                                        // blocked.
                                                        tagged.put(
                                                                "key",
                                                                ClearanceService.key(
                                                                        String.valueOf(
                                                                                event.get(
                                                                                        "protocol")),
                                                                        String.valueOf(
                                                                                event.get(
                                                                                        "destination")),
                                                                        org.fuin.porelo.wire.varlink
                                                                                .VarlinkNumbers
                                                                                .wholeInt(
                                                                                        event.get(
                                                                                                "port"))
                                                                                .orElse(0)));
                                                        // Never waits: a client that stopped
                                                        // reading must not block the subscription,
                                                        // which is on the path of every dropped
                                                        // packet. What does not fit is counted and
                                                        // told to the client.
                                                        events.offer(tagged);
                                                        return !Thread.currentThread()
                                                                .isInterrupted();
                                                    });
                                        } catch (RuntimeException | java.io.IOException ex) {
                                            // The watcher went away, which is how a task ending
                                            // looks from here.
                                        }
                                    }));
        }
    }

    /**
     * Returns a running task's clearance socket, or {@code null} when it has none.
     *
     * @param context Where the paths come from.
     * @param task Container name.
     * @return The socket, or {@code null}.
     */
    static @Nullable Path clearanceSocket(PoreloContext context, String task) {
        if (!ContainerName.isTask(task)) {
            return null;
        }
        final Path socket = context.paths().tasks().containerState(task).resolve("clearance.sock");
        return Files.exists(socket) ? socket : null;
    }

    static void sleep(java.time.Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new VarlinkException("interrupted");
        }
    }

    /**
     * Returns the log line one Start leaves behind.
     *
     * <p>Names and the outcome only: a request can carry a prompt, and a log is not where that
     * goes.
     *
     * @param task The task name asked for, or empty for the default.
     * @param container The container it produced or found, or empty when there is none.
     * @param code The exit code the caller was given.
     * @return One line.
     */
    static String startLine(String task, String container, int code) {
        final String name = !container.isEmpty() ? container : task.isEmpty() ? "shell" : task;
        return "start " + name + ": exit " + code;
    }

    /**
     * Returns the log line one Start leaves behind, with the host's refusal in its own words.
     *
     * <p>Only the host's words are added: porelo-host's diagnostics are safe by its contract and
     * hold no part of the request, and without them a refusal said only its exit code.
     *
     * @param task The task name asked for, or empty for the default.
     * @param container The container it produced or found, or empty when there is none.
     * @param code The exit code the caller was given.
     * @param why The host's refusal, or {@code null} when the host refused nothing.
     * @return One line.
     */
    static String startLine(
            String task,
            String container,
            int code,
            @org.jspecify.annotations.Nullable String why) {
        final String line = startLine(task, container, code);
        return why == null || why.isBlank()
                ? line
                : line + "; " + why.strip().replaceAll("\\p{Cntrl}", "?");
    }

    /** How often the talk stream looks for new record lines. */
    static final java.time.Duration TALK_INTERVAL = java.time.Duration.ofSeconds(2);

    /**
     * Sends whatever the launch prints as it prints it.
     *
     * <p>A writer rather than a collected string, because the point of streaming is that the client
     * sees the image build while it happens.
     */
    static final class StreamingWriter extends java.io.Writer {

        private final VarlinkServer.Replies replies;

        private final StringBuilder line = new StringBuilder();

        /** Set once the client has gone, after which this stops trying to reach it. */
        private boolean gone;

        StreamingWriter(VarlinkServer.Replies replies) {
            this.replies = replies;
        }

        @Override
        public void write(char[] buffer, int offset, int length) {
            line.append(buffer, offset, length);
            int end;
            while ((end = line.indexOf("\n")) >= 0) {
                final String complete = line.substring(0, end);
                line.delete(0, end + 1);
                send(Map.of("line", complete));
            }
        }

        void send(Map<String, Object> parameters) {
            if (gone) {
                return;
            }
            try {
                replies.more(parameters);
            } catch (java.io.IOException ex) {
                // A disconnected client must not cancel the task it asked to start.
                gone = true;
            }
        }

        @Override
        public void flush() {
            // Lines are sent as they complete; a partial one waits for its newline.
        }

        @Override
        public void close() {
            // Nothing to release: the connection belongs to the server.
        }
    }

    /**
     * Returns a project that has a conversation, or refuses.
     *
     * @param context Where the projects are.
     * @param name The project.
     * @return The project.
     */
    static org.fuin.porelo.core.project.Project conversational(PoreloContext context, String name) {
        final org.fuin.porelo.core.project.Project project;
        try {
            project = org.fuin.porelo.app.model.GateSupport.byName(context, name);
        } catch (RuntimeException ex) {
            throw new VarlinkException(INTERFACE + ".NoSuchProject", Map.of("project", name));
        }
        if (org.fuin.porelo.app.messaging.TaskChats.schemes(context, project).isEmpty()) {
            throw new VarlinkException(INTERFACE + ".NoConversation", Map.of("project", name));
        }
        return project;
    }

    /**
     * Returns this machine's public message key, as a project's {@code machine-signers} names it.
     *
     * @param context This machine.
     * @return {@code principal}, {@code key}, {@code line} and {@code fingerprint}.
     */
    static Map<String, Object> messageKey(PoreloContext context) {
        final String principal = "porelo@" + hostName();
        try {
            final org.fuin.porelo.vault.SigningKey key =
                    org.fuin.porelo.app.signing.HostKey.loadOrCreate(
                            context.paths().messaging().messageKey(), principal);
            final String line =
                    org.fuin.porelo.app.signing.HostKey.allowedSignersLine(key, principal);
            final String publicKey = line.substring(line.indexOf(' ') + 1);
            final String fingerprint =
                    org.fuin.porelo.app.signing.SignedBy.fingerprintOf(publicKey);
            return Map.of(
                    "principal",
                    principal,
                    "key",
                    publicKey,
                    "line",
                    line,
                    "fingerprint",
                    fingerprint == null ? "" : fingerprint);
        } catch (java.io.IOException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            FileFailure.said("this machine's message key cannot be read", ex)));
        }
    }

    static String hostName() {
        try {
            return java.net.InetAddress.getLocalHost().getHostName();
        } catch (java.net.UnknownHostException ex) {
            return "localhost";
        }
    }

    /**
     * Runs the daemon until it is stopped.
     *
     * @param args Ignored; the socket location comes from the environment, like everything else.
     */
    /** What porelod prints when asked what it is, rather than starting. */
    static final String USAGE =
            """
            Usage: porelod [--help] [--version]

            Serves the Porelo domain over an owner-only unix socket, for an interface on this
            machine or one reached through an ssh forward. It takes no options: what it serves,
            and where, comes from the same configuration the CLI reads.

            A remote interface reaches it with 'porelo daemon connect' as an ssh ProxyCommand;
            the daemon itself never binds a network port.""";

    /**
     * Answers an argument without starting anything, or says there is nothing to answer.
     *
     * <p>Anything a person types to find out what a binary is must not be the thing that starts it.
     *
     * @param args What was passed.
     * @param out Where an answer goes.
     * @param err Where a refusal goes.
     * @return The exit code to use, or {@code null} to start the daemon.
     */
    static java.lang.@org.jspecify.annotations.Nullable Integer answer(
            String[] args, java.io.PrintStream out, java.io.PrintStream err) {
        if (args.length == 0) {
            return null;
        }
        // Checked before anything is answered, so that order cannot decide the outcome. Acting on
        // the first recognized option would let '--version --deamon' print a version and exit 0,
        // reporting success for a command line that contains a mistake.
        for (final String argument : args) {
            if (!java.util.List.of("--help", "-h", "--version", "-V").contains(argument)) {
                // Refused rather than ignored: an argument somebody meant, spelled wrong, would
                // start a
                // daemon that does not do the thing they asked for.
                err.println("porelod: unknown option '" + argument + "'");
                err.println(USAGE);
                err.flush();
                return 64;
            }
        }
        if (java.util.List.of(args).contains("--help") || java.util.List.of(args).contains("-h")) {
            out.println(USAGE);
            out.flush();
            return 0;
        }
        out.println("porelod " + org.fuin.porelo.app.cli.PoreloVersion.version());
        out.flush();
        return 0;
    }

    public static void main(final String[] args) {
        // Before any thread waits on a socket: the runtime reads it once.
        org.fuin.porelo.core.process.SocketPollers.onOrdinaryThreads();
        // Before all else: where it applies, this process is replaced by itself in the AppArmor
        // profile a task's socket peer must wear, and nothing done before would survive it.
        org.fuin.porelo.app.AppArmorEntry.enter();
        // Before anything is written or started: the mirrors and everything else this writes are
        // this account's alone, whatever umask the service manager gave it.
        try {
            org.fuin.porelo.core.hardening.OwnerOnlyFiles.fromNowOn();
        } catch (final RuntimeException ex) {
            exitWith(70, ex);
        }
        final Integer answered = answer(args, System.out, System.err);
        if (answered != null) {
            System.exit(answered);
        }
        // Before anything reads the vault: this process answers for every credential, and a core
        // dump of it, or a debugger of the same user attached, is a copy of each. Process-wide,
        // for its life; a client asks the Process method for what /proc/<pid> no longer shows.
        try {
            org.fuin.porelo.core.hardening.ProcessHardening.disableDumping();
        } catch (RuntimeException ex) {
            exitWith(70, ex);
        }
        // Started here and not in serving(): this is the one thing the daemon does that reaches the
        // network on its own, and nothing in a test should do that by existing.
        final java.time.Duration every =
                org.fuin.porelo.app.project.UpstreamWatch.interval(System::getenv);
        // Messages move because this goes and looks: the daemon binds no network interface, so
        // nothing can be pushed to it. Started here for the same reason as the upstream watch -
        // nothing in a test should walk a machine's mailboxes by existing.
        final java.time.Duration messages =
                org.fuin.porelo.app.messaging.MessageWatch.interval(System::getenv);
        // Each opening of a vault by this daemon moves what an older Porelo kept in it, before any
        // credential is answered.
        final PoreloContext context =
                checkedContext(
                        PoreloContext.real(
                                org.fuin.porelo.app.model.OldForgeEntries.hook(),
                                org.fuin.porelo.app.Composition.RUNTIMES,
                                org.fuin.porelo.app.Composition::reader));
        // Who the person's socket answers, named once: a daemon that cannot name it stops here.
        final org.fuin.porelo.wire.varlink.Caller.Owner caller =
                ownerOrExit(context.paths().daemonSocket());
        try (Watches watches = watches(context, every, messages)) {
            serve(watches, every, messages, caller);
        } catch (RuntimeException ex) {
            exitWith(70, ex);
        }
    }

    /**
     * The person's socket: its close stops the sweep and closes the vault's owner after it.
     *
     * <p>Its source names every caller it lets through the owner and never a task, so a method's
     * {@link org.fuin.porelo.wire.varlink.Allowed} refuses nothing here that the owner may call.
     */
    private static final class DaemonSocket extends VarlinkServer {

        private final ReadingSweep sweep;

        private final org.fuin.porelo.app.base.HostVaultOwner owner;

        /** Answers the account that owns the socket's directory. */
        DaemonSocket(
                final Path socket,
                final VarlinkServer.PeerReader peers,
                final ReadingSweep sweep,
                final org.fuin.porelo.app.base.HostVaultOwner owner) {
            super(socket, INTERFACE, peers);
            this.sweep = sweep;
            this.owner = owner;
        }

        /** Answers the callers the source establishes. */
        DaemonSocket(
                final Path socket,
                final org.fuin.porelo.wire.varlink.CallerSource callers,
                final ReadingSweep sweep,
                final org.fuin.porelo.app.base.HostVaultOwner owner) {
            super(socket, INTERFACE, callers);
            this.sweep = sweep;
            this.owner = owner;
        }

        @Override
        public void close() {
            try {
                super.close();
            } finally {
                try {
                    sweep.close();
                } finally {
                    owner.close();
                }
            }
        }
    }

    /**
     * Names the owner by the owner of the socket's directory, as this process's uid, or stops the
     * daemon when it cannot: a daemon that cannot name its owner does not serve.
     */
    private static org.fuin.porelo.wire.varlink.Caller.Owner ownerOrExit(final Path socket) {
        try {
            return OwnerAccount.of(socket, org.fuin.porelo.core.process.SocketPeer.ownUid());
        } catch (java.io.IOException ex) {
            exitWith(78, new java.io.UncheckedIOException(ex.getMessage(), ex));
            throw new IllegalStateException("exited", ex);
        }
    }

    /** Says why the daemon stops, and stops with the code. */
    private static void exitWith(final int code, final RuntimeException ex) {
        System.err.println("porelod: " + ex.getMessage());
        System.err.flush();
        System.exit(code);
    }

    /** The machine's context, its settings read before anything starts. */
    private static PoreloContext checkedContext(final PoreloContext context) {
        // Before anything starts: a misspelt or bad setting stops here, named, rather than leaving
        // a limit at a value the person did not choose.
        try {
            context.account();
        } catch (IllegalArgumentException | java.io.UncheckedIOException ex) {
            exitWith(78, ex);
        }
        // A daemon that ended in the middle of deriving a host key's public half left a copy of
        // that key behind: gone before anything else runs.
        org.fuin.porelo.app.vault.HostIdentity.clearDerivations(context.paths());
        return context;
    }

    /** Serves the socket until the process ends. */
    private static void serve(
            final Watches watches,
            final java.time.Duration every,
            final java.time.Duration messages,
            final org.fuin.porelo.wire.varlink.Caller.Owner caller) {
        final PoreloContext owned = watches.context();
        final Path socket = owned.paths().daemonSocket();
        final org.fuin.porelo.app.vault.AgentSignInRuns signIns =
                org.fuin.porelo.app.vault.AgentSignInRuns.of(owned);
        // Closed last: it is the first resource, so no reading outlives the sockets.
        try (org.fuin.porelo.app.agents.KnownAgents known =
                        new org.fuin.porelo.app.agents.KnownAgents(
                                owned,
                                line -> {
                                    System.err.println("porelod: " + line);
                                    System.err.flush();
                                });
                VarlinkServer server =
                        serving(
                                owned,
                                socket,
                                org.fuin.porelo.core.process.SocketPeer::read,
                                caller,
                                signIns,
                                new ReadingSweep(owned.limits().polling(ReadingSweep.EVERY)),
                                watches.reviews(),
                                known);
                McpTaskSockets taskSockets =
                        new McpTaskSockets(owned, signIns, watches.reviews())) {
            // A task's start asks for its MCP socket through this; nothing else installs one.
            org.fuin.porelo.app.task.McpDaemonSockets.install(taskSockets);
            // On this thread, before anything that could call podman beside it is started.
            firstPodmanCall(owned, System.out);
            // A task still running keeps its porelo-mcp, pointed at a socket the daemon before
            // this one unlinked: each gets it back at the same path, or is ended.
            reopenTaskSockets(taskSockets, System.out);
            closeOnSignal(taskSockets, server);
            // Started here and not in serving(), as nothing in a test should start agents by
            // existing: the first Agents call finds them known.
            known.fill();
            final boolean noticing = startBackgroundWork(owned, watches);
            // An update replaces this binary and starts nothing: this notices, and has the
            // account's own manager restart the daemon on the new one.
            SelfReplacement.ofThisProcess(owned.runner(), owned.limits()).start();
            announce(socket, every, messages, noticing);
            server.run();
        }
    }

    /**
     * Closes the sockets when the process is signalled. try-with-resources does not run for a
     * signal, and a signal is how a daemon normally ends - systemctl stop, a kill, a terminal
     * closing. Without this the socket file outlived the process that bound it, and an interface
     * met a name that answers nothing: it connects, is refused, and cannot tell that from a daemon
     * still starting. SIGKILL still leaves it, and nothing can change that; the next start unlinks
     * a socket it has proved nobody is listening on.
     */
    private static void closeOnSignal(
            final McpTaskSockets taskSockets, final VarlinkServer server) {
        Runtime.getRuntime()
                .addShutdownHook(
                        new Thread(
                                () -> {
                                    try {
                                        taskSockets.close();
                                    } finally {
                                        server.close();
                                    }
                                },
                                "porelod-shutdown"));
    }

    /**
     * Starts what runs beside the socket: the settling of runs, the upstream and mail watches and
     * the sweep of task rooms.
     *
     * @return Whether the mail watch notices a message landing here at once.
     */
    private static boolean startBackgroundWork(final PoreloContext owned, final Watches watches) {
        // A run started here waits here, and its agent outlives a restart of this daemon: at this
        // start and once a minute, a run that ended while nothing waited on it is settled, and one
        // whose limit passed is ended as its own wait would have ended it. Settled before anything
        // reads which tasks a restart interrupted.
        final org.fuin.porelo.app.task.RunLimitWatch runs =
                new org.fuin.porelo.app.task.RunLimitWatch(
                        owned,
                        owned.limits().polling(org.fuin.porelo.app.task.RunLimitWatch.INTERVAL),
                        PoreloDaemon::said);
        runs.settleOnce();
        watches.upstream().start();
        watches.mail().start();
        // A task whose container ended without a stop leaves its room as a stopped one does: at
        // this start, which covers a machine that was off, once a minute, and when the vault
        // opens. Started here for the same reason as the watches: nothing in a test should ask a
        // transport by existing.
        new org.fuin.porelo.app.messaging.TaskRoomSweep(
                        owned,
                        org.fuin.porelo.app.messaging.TaskRoomSweep.INTERVAL,
                        PoreloDaemon::said)
                .start();
        runs.start();
        // Both: the watch answers at once where a message is already on this machine, and the
        // timer still goes and asks, because a watch can miss things and a transport that fetches
        // from elsewhere has to be asked rather than waited on.
        return watches.mail().startNotices();
    }

    private static void said(final String line) {
        System.out.println("porelod: " + line);
        System.out.flush();
    }

    private static void announce(
            final Path socket,
            final java.time.Duration every,
            final java.time.Duration messages,
            final boolean noticing) {
        System.out.println("porelod listening on " + socket);
        System.out.println(
                messages.isZero() || messages.isNegative()
                        ? "not moving messages ("
                                + org.fuin.porelo.app.messaging.MessageWatch.INTERVAL_VARIABLE
                                + "=0)"
                        : "moving every mailbox along every "
                                + messages.toSeconds()
                                + " seconds"
                                + (noticing
                                        ? ", and at once when one lands here"
                                        : " (this machine cannot watch directories)"));
        System.out.println(
                every.isZero() || every.isNegative()
                        ? "not measuring how far projects are behind upstream ("
                                + org.fuin.porelo.app.project.UpstreamWatch.INTERVAL_VARIABLE
                                + "=0)"
                        : "measuring how far projects are behind upstream every "
                                + every.toMinutes()
                                + " minutes");
        System.out.flush();
    }
}
