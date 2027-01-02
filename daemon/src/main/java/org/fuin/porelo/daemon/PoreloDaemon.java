package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.TaskRequestMapper.key;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.clearance.ClearanceService;
import org.fuin.porelo.contracts.daemon.taskcontrol.AgentsAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.AgentsRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.ProjectsAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.ProjectsRequest;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.HttpServer;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.contracts.http.PeerCallerSource;
import org.fuin.porelo.contracts.http.PeerReader;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.core.process.SocketClients;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.wire.SocketContext;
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
 * <p><strong>HTTP over that socket, with generated contracts.</strong> Every area serves the
 * contract porelo-contracts generates for it, as an adapter serves its own, so there is one
 * protocol, one reading of a call and one way to stream an answer.
 *
 * <p><strong>The daemon is not a task's parent.</strong> It starts nothing and owns nothing: task
 * containers belong to the container runtime and their helpers are their own processes, recorded in
 * each task's state directory. Killing this leaves every running task exactly where it was, which
 * is what makes restarting it safe.
 */
public final class PoreloDaemon {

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
    public static DaemonSocket serving(PoreloContext supplied, Path socket) {
        return serving(supplied, socket, org.fuin.porelo.core.process.SocketPeer::read);
    }

    /** Serves the same methods with an injectable kernel peer check. */
    public static DaemonSocket serving(PoreloContext supplied, Path socket, PeerReader peers) {
        return serving(supplied, socket, peers, null);
    }

    private static DaemonSocket serving(
            PoreloContext supplied,
            Path socket,
            PeerReader peers,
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
    static DaemonSocket serving(
            PoreloContext supplied,
            Path socket,
            PeerReader peers,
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
    static DaemonSocket serving(
            PoreloContext supplied,
            Path socket,
            PeerReader peers,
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
    static DaemonSocket serving(
            PoreloContext supplied,
            Path socket,
            PeerReader peers,
            org.fuin.porelo.contracts.http.Caller.@Nullable Owner caller,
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
    static DaemonSocket servingKnown(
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
     * Serves the methods as {@link #serving(PoreloContext, Path, PeerReader,
     * org.fuin.porelo.contracts.http.Caller.Owner, org.fuin.porelo.app.vault.AgentSignInRuns,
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
    static DaemonSocket serving(
            PoreloContext supplied,
            Path socket,
            PeerReader peers,
            org.fuin.porelo.contracts.http.Caller.@Nullable Owner caller,
            org.fuin.porelo.app.vault.@Nullable AgentSignInRuns suppliedSignIns,
            ReadingSweep sweep,
            @Nullable ReviewParts reviews,
            org.fuin.porelo.app.agents.@Nullable KnownAgents known) {
        return serving(
                supplied,
                socket,
                peers,
                caller,
                suppliedSignIns,
                sweep,
                reviews,
                known,
                OfferedFunctions.ALL);
    }

    /**
     * Serves the methods of the functions given, as {@link #serving(PoreloContext, Path,
     * PeerReader, org.fuin.porelo.contracts.http.Caller.Owner,
     * org.fuin.porelo.app.vault.AgentSignInRuns, ReadingSweep, ReviewParts,
     * org.fuin.porelo.app.agents.KnownAgents)} serves those of every one.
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
     * @param functions The functions the daemon offers.
     * @return The server, not yet running.
     */
    static DaemonSocket serving(
            PoreloContext supplied,
            Path socket,
            PeerReader peers,
            org.fuin.porelo.contracts.http.Caller.@Nullable Owner caller,
            org.fuin.porelo.app.vault.@Nullable AgentSignInRuns suppliedSignIns,
            ReadingSweep sweep,
            @Nullable ReviewParts reviews,
            org.fuin.porelo.app.agents.@Nullable KnownAgents known,
            OfferedFunctions functions) {
        return serving(
                supplied,
                socket,
                peers,
                caller,
                suppliedSignIns,
                sweep,
                reviews,
                known,
                functions,
                null);
    }

    /**
     * Serves the methods as the one above does, from the inventory given, which the daemon's own
     * watch of the tasks reads too.
     *
     * @param inventory What tasks exist, or {@code null} for one of this server's own.
     * @return The server, not yet running.
     */
    private static DaemonSocket serving(
            PoreloContext supplied,
            Path socket,
            PeerReader peers,
            org.fuin.porelo.contracts.http.Caller.@Nullable Owner caller,
            org.fuin.porelo.app.vault.@Nullable AgentSignInRuns suppliedSignIns,
            ReadingSweep sweep,
            @Nullable ReviewParts reviews,
            org.fuin.porelo.app.agents.@Nullable KnownAgents known,
            OfferedFunctions functions,
            @Nullable TaskInventory inventory) {
        // A server that cannot be made, its socket taken or a method that fails to register,
        // leaves no sweep on the shared timer for the life of the process; an Error neither.
        boolean served = false;
        try {
            final DaemonSocket server =
                    made(
                            supplied,
                            socket,
                            peers,
                            caller,
                            suppliedSignIns,
                            sweep,
                            reviews,
                            known,
                            functions,
                            inventory);
            served = true;
            return server;
        } finally {
            if (!served) {
                sweep.close();
            }
        }
    }

    private static DaemonSocket made(
            PoreloContext supplied,
            Path socket,
            PeerReader peers,
            org.fuin.porelo.contracts.http.Caller.@Nullable Owner caller,
            org.fuin.porelo.app.vault.@Nullable AgentSignInRuns suppliedSignIns,
            ReadingSweep sweep,
            @Nullable ReviewParts reviews,
            org.fuin.porelo.app.agents.@Nullable KnownAgents known,
            OfferedFunctions functions,
            @Nullable TaskInventory suppliedInventory) {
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
        final org.fuin.porelo.contracts.http.Caller.Owner person =
                caller != null ? caller : ownerOf(socket);
        final DaemonContracts contracts =
                new DaemonContracts(DaemonContracts.Rules.NONE, functions);
        // One for the daemon's life: what it derives about waiting for a person is read at a pace
        // that is cheap only when the same instance is asked again.
        final TaskInventory inventory =
                suppliedInventory == null ? TaskInventory.deriving(context) : suppliedInventory;

        // Stop and Remove come from TaskControl, which is what 'porelo task stop' and 'porelo task
        // remove' render. The refusals are the reason that matters: one that exists in the CLI and
        // not here would be a task removed, over this socket, with work in it.
        final TaskControl control = new TaskControl(context);

        // Streaming: A client that polls lags a prompt that expires, which is why these exist at
        // all. Each ends when its client goes away: it asks between its waits whether the client is
        // still there. Sending to a closed connection used to be the only sign, so a stream with no
        // news ran for the daemon's life after its client had reconnected.

        register(
                contracts,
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
                person,
                known == null ? new org.fuin.porelo.app.agents.KnownAgents(context) : known);
        return DaemonSocket.bind(
                new HttpServer.Settings(
                        socket,
                        TracedRoutes.ofPerson(contracts.routes(), context),
                        new PeerCallerSource(peers, person),
                        SocketContext::openUnixSocket,
                        () -> DaemonDocument.of(contracts.routes(), person),
                        Limits.LARGEST_ANSWER,
                        Limits.LARGEST_ANSWER,
                        ProgramLog.lines(
                                "porelod: ", "the server of the person's socket wrote a line")),
                sweep,
                owner);
    }

    /**
     * Registers every area's methods on a server: the person's socket takes them all, a task's MCP
     * socket only those its project's file allows ({@link McpTaskSockets}).
     *
     * <p>Each method names the kinds of caller it answers: {@link
     * org.fuin.porelo.contracts.http.Allowed#OWNER_OR_TASK} where the contract marks it {@code
     * x-mcp: true}, {@link org.fuin.porelo.contracts.http.Allowed#OWNER} for every other one. That
     * is the kind gate alone, never what a task may reach: the person's socket names every caller
     * it lets through the owner, and a task's socket holds each call to the project's file and the
     * task's own, as {@link McpTaskSockets} says. Every method is registered in the form that is
     * handed its caller, the one the server established for each call.
     *
     * @param contracts Where each area adds its contract; it takes those of the functions the
     *     daemon offers and leaves out every other one.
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
            DaemonContracts contracts,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReadingSweep sweep,
            ReviewParts reviews,
            org.fuin.porelo.contracts.http.Caller.@Nullable Owner bringingBack) {
        // A task's socket answers no Agents call, so its own is never filled.
        register(
                contracts,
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
     * Registers every area's methods, as {@link #register(DaemonContracts, PoreloContext,
     * TaskInventory, TaskControl, org.fuin.porelo.app.vault.AgentSignInRuns, ReadingSweep,
     * ReviewParts, org.fuin.porelo.contracts.http.Caller.Owner)} does, with the agents given.
     *
     * @param contracts Where each area adds its contract.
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
            DaemonContracts contracts,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReadingSweep sweep,
            ReviewParts reviews,
            org.fuin.porelo.contracts.http.Caller.@Nullable Owner bringingBack,
            org.fuin.porelo.app.agents.KnownAgents known) {
        // Each area adds its own contract, from its own file, in the order Describe names them.
        TaskMethods.add(
                contracts,
                context,
                inventory,
                control,
                signIns,
                sweep,
                reviews,
                bringingBack,
                new TaskListings() {
                    @Override
                    public ProjectsAnswer projects(final Call<ProjectsRequest> call)
                            throws java.io.IOException {
                        return ProjectRows.projects(context);
                    }

                    @Override
                    public AgentsAnswer agents(final Call<AgentsRequest> call) {
                        return AgentRows.agents(known);
                    }
                });
        ProjectMethods.add(contracts, context, inventory, sweep);
        EgressMethods.add(contracts, context, inventory);
        VaultMethods.add(contracts, context, inventory);
        // The review's parts, the same the command line and a pass by hand use.
        GateMethods.add(
                contracts,
                context,
                sweep,
                org.fuin.porelo.app.gate.CommentIntake.Parts.of(context),
                reviews);
        AgentMethods.add(contracts, context, known, signIns);
        MessagingMethods.add(contracts, context, sweep);
        MachineMethods.add(contracts, context);
        EventMethods.add(contracts, context);
    }

    /**
     * Returns the account a server without an owner read at the daemon's start answers.
     *
     * @param socket The server's socket.
     * @return It, as a caller.
     */
    private static org.fuin.porelo.contracts.http.Caller.Owner ownerOf(final Path socket) {
        try {
            return OwnerAccount.of(socket, org.fuin.porelo.core.process.SocketPeer.ownUid());
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex.getMessage(), ex);
        }
    }

    static PoreloContext ownedContext(PoreloContext context) {
        final var owner =
                new org.fuin.porelo.app.base.HostVaultOwner(
                        context.vaultEntries()::drop,
                        new org.fuin.porelo.app.base.KernelHostShare(context.paths()));
        final PoreloContext owned = context.withHostVault(owner);
        try {
            owner.restore();
        } catch (org.fuin.porelo.vault.VaultException ex) {
            // The vault stays shut, and the daemon serves everything else.
            said(String.valueOf(ex.getMessage()));
        }
        return owned;
    }

    record Watches(
            PoreloContext context,
            org.fuin.porelo.app.project.UpstreamWatch upstream,
            org.fuin.porelo.app.messaging.MessageWatch mail,
            org.fuin.porelo.app.export.ExportSender export,
            ReviewParts reviews,
            org.fuin.porelo.core.feature.FeatureNeeds needs)
            implements AutoCloseable {
        @Override
        public void close() {
            try {
                mail.close();
                upstream.close();
                export.close();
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
                new org.fuin.porelo.app.export.ExportSender(context, PoreloDaemon::said),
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
        return TaskRequestMapper.projectFile(name, context);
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
                                        try (org.fuin.porelo.contracts.http.HttpClient client =
                                                SocketClients.unrecorded(
                                                        new org.fuin.porelo.contracts.http
                                                                .HttpClient.Settings(
                                                                socket,
                                                                context.limits().call(),
                                                                null))) {
                                            new org.fuin.porelo.contracts.daemon.clearance
                                                            .ClearanceClient(client)
                                                    .subscribe(
                                                            new org.fuin.porelo.contracts.daemon
                                                                    .clearance.SubscribeRequest(),
                                                            org.fuin.porelo.contracts.http.Limits
                                                                    .none(),
                                                            event -> {
                                                                // Never waits: a client that
                                                                // stopped reading must not block
                                                                // the subscription, which is on
                                                                // the path of every dropped
                                                                // packet. What does not fit is
                                                                // counted and told to the client.
                                                                events.offer(
                                                                        tagged(
                                                                                task.name(),
                                                                                event.value()));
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
     * A watcher's event with the task it came from and the key that answers it: one socket carries
     * the prompts of every task, and an answer goes back to the one that asked. The key is made
     * here where the event has none, so a client never rebuilds it from the other fields.
     */
    private static Map<String, Object> tagged(
            final String task,
            final org.fuin.porelo.contracts.daemon.clearance.SubscribeAnswer event) {
        final Map<String, Object> tagged = new LinkedHashMap<>(event.toDocument());
        // Empty on a decision, and on a question a task's own process reported.
        tagged.putIfAbsent("at", "");
        tagged.putIfAbsent("prefix", "");
        tagged.putIfAbsent("deadline", "");
        tagged.put("task", task);
        tagged.put(
                "key",
                ClearanceService.key(event.protocol(), event.destination(), (int) event.port()));
        return tagged;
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
            throw new IllegalStateException("interrupted", ex);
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
            throw new org.fuin.porelo.contracts.daemon.common.NoSuchProject(name);
        }
        if (org.fuin.porelo.app.messaging.TaskChats.schemes(context, project).isEmpty()) {
            throw new org.fuin.porelo.contracts.daemon.common.NoConversation(name);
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
            throw new org.fuin.porelo.contracts.daemon.common.Failed(
                    FileFailure.said("this machine's message key cannot be read", ex));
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
            org.fuin.porelo.app.PrivateFolders.fromNowOn(
                    org.fuin.porelo.core.config.XdgPaths.current());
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
        // Here and nowhere else in porelod: everything it does and starts belongs to this one.
        org.fuin.porelo.core.process.RunningTelemetry.install(
                org.fuin.porelo.telemetry.Telemetry.service(
                        "porelod",
                        org.fuin.porelo.app.cli.PoreloVersion.version(),
                        System.getenv()));
        // For its whole life, so nothing puts an earlier one back.
        org.fuin.porelo.core.process.StepLog.install(
                org.fuin.porelo.core.process.StepLog.of(
                        "porelod", new org.fuin.porelo.core.process.StepJournal()));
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
        final PoreloContext started =
                checkedContext(
                        PoreloContext.real(
                                org.fuin.porelo.app.model.OldForgeEntries.hook(),
                                org.fuin.porelo.app.Composition.RUNTIMES,
                                org.fuin.porelo.app.Composition::reader));
        final PoreloContext context =
                started.withEnvironment(
                        new AgentSocket(
                                started.runner(),
                                started::limits,
                                started.environment(),
                                org.fuin.porelo.core.process.SocketPeer::ownUid));
        // Who the person's socket answers, named once: a daemon that cannot name it stops here.
        final org.fuin.porelo.contracts.http.Caller.Owner caller =
                ownerOrExit(context.paths().daemonSocket());
        try (Watches watches = watches(context, every, messages)) {
            serve(watches, every, messages, caller);
        } catch (RuntimeException ex) {
            exitWith(70, ex);
        }
    }

    /**
     * Names the owner by the owner of the socket's directory, as this process's uid, or stops the
     * daemon when it cannot: a daemon that cannot name its owner does not serve.
     */
    private static org.fuin.porelo.contracts.http.Caller.Owner ownerOrExit(final Path socket) {
        try {
            return OwnerAccount.of(socket, org.fuin.porelo.core.process.SocketPeer.ownUid());
        } catch (java.io.IOException ex) {
            exitWith(78, new java.io.UncheckedIOException(ex.getMessage(), ex));
            throw new IllegalStateException("exited", ex);
        }
    }

    /** Says why the daemon stops, and stops with the code. */
    private static void exitWith(final int code, final RuntimeException ex) {
        ProgramLog.failed("porelod: " + ex.getMessage(), "porelod stops", ex);
        // The process ends here, so what it said last is sent before it does.
        org.fuin.porelo.core.process.RunningTelemetry.current().close();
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
            final org.fuin.porelo.contracts.http.Caller.Owner caller) {
        final PoreloContext owned = watches.context();
        final Path socket = owned.paths().daemonSocket();
        final org.fuin.porelo.app.vault.AgentSignInRuns signIns =
                org.fuin.porelo.app.vault.AgentSignInRuns.of(owned);
        final TaskInventory inventory = TaskInventory.deriving(owned);
        // Closed last: it is the first resource, so no reading outlives the sockets.
        try (org.fuin.porelo.app.agents.KnownAgents known =
                        new org.fuin.porelo.app.agents.KnownAgents(
                                owned,
                                ProgramLog.lines(
                                        "porelod: ", "the agents could not be read at the start"));
                DaemonSocket server =
                        serving(
                                owned,
                                socket,
                                org.fuin.porelo.core.process.SocketPeer::read,
                                caller,
                                signIns,
                                new ReadingSweep(owned.limits().polling(ReadingSweep.EVERY)),
                                watches.reviews(),
                                known,
                                OfferedFunctions.ALL,
                                inventory);
                McpTaskSockets taskSockets =
                        new McpTaskSockets(owned, signIns, watches.reviews(), inventory);
                // Closed first, so it has written its last line before another daemon may begin.
                org.fuin.porelo.app.task.ActivityWatch activity =
                        new org.fuin.porelo.app.task.ActivityWatch(
                                org.fuin.porelo.app.task.ActivityWatch.Parts.of(
                                        owned, inventory))) {
            // The socket is this daemon's now, and no call is answered yet: what lies there is an
            // earlier daemon's.
            org.fuin.porelo.app.gate.SignedMerging.clear(owned);
            new org.fuin.porelo.app.task.TaskDownloads(
                            org.fuin.porelo.app.task.TaskDownloads.Parts.of(owned))
                    .clear();
            // A task's start asks for its MCP socket through this; nothing else installs one.
            org.fuin.porelo.app.task.McpDaemonSockets.install(taskSockets);
            // On this thread, before anything that could call podman beside it is started.
            firstPodmanCall(owned, System.out);
            // A task still running keeps its porelo-mcp, pointed at a socket the daemon before
            // this one unlinked: each gets it back at the same path, or is ended.
            reopenTaskSockets(taskSockets, System.out);
            closeOnSignal(activity, taskSockets, server);
            // Started here and not in serving(), as nothing in a test should start agents by
            // existing: the first Agents call finds them known.
            known.fill();
            final boolean noticing = startBackgroundWork(owned, watches);
            activity.start();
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
            final org.fuin.porelo.app.task.ActivityWatch activity,
            final McpTaskSockets taskSockets,
            final DaemonSocket server) {
        Runtime.getRuntime()
                .addShutdownHook(
                        new Thread(
                                () -> {
                                    activity.close();
                                    try {
                                        taskSockets.close();
                                    } finally {
                                        closed(server);
                                    }
                                },
                                "porelod-shutdown"));
    }

    /** Closes the server, then sends what is still recorded, within the library's bound. */
    static void closed(final DaemonSocket server) {
        try {
            server.close();
        } finally {
            TracedRoutes.endOpen();
            org.fuin.porelo.core.process.RunningTelemetry.current().close();
        }
    }

    /**
     * Starts what runs beside the socket: the settling of runs, the ending of tasks that end by
     * themselves, the upstream and mail watches and the sweep of task rooms.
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
        // A task started to end by itself waits for decisions a person may take days later: only
        // the daemon is there then to end it.
        new org.fuin.porelo.app.task.SettledWatch(owned, PoreloDaemon::said).start();
        watches.export().start();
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
