package org.fuin.porelo.daemon;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.GateSupport;
import org.fuin.porelo.app.PoreloContext;
import org.fuin.porelo.app.ProjectInventory;
import org.fuin.porelo.app.TaskControl;
import org.fuin.porelo.app.TaskInventory;
import org.fuin.porelo.app.TaskLaunch;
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
     * one, so a frontend built against either keeps working while a fleet is upgraded piecemeal.
     *
     * <p>{@code GetInfo} lists what a daemon offers, so a client picks the newest name it
     * understands rather than comparing version numbers. The rest is per-method: calling something
     * an older daemon does not have answers {@code MethodNotFound}, which lets an interface disable
     * one feature instead of refusing to connect.
     */
    public static final String INTERFACE = TasksContract.INTERFACE;

    /** Name of the socket inside Porelo's runtime directory. */
    public static final String SOCKET = "porelod.sock";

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

    /** Most bytes one tail reply carries, so a huge log cannot become one huge message. */
    static final long MAX_CHUNK = 64 * 1024;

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
            org.fuin.porelo.app.@Nullable AgentSignInRuns suppliedSignIns) {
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
            org.fuin.porelo.app.@Nullable AgentSignInRuns suppliedSignIns,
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
            org.fuin.porelo.app.@Nullable AgentSignInRuns suppliedSignIns,
            ReadingSweep sweep,
            @Nullable ReviewParts reviews) {
        // A server that cannot be made, its socket taken or a method that fails to register,
        // leaves no sweep on the shared timer for the life of the process; an Error neither.
        boolean served = false;
        try {
            final VarlinkServer server =
                    made(supplied, socket, peers, suppliedSignIns, sweep, reviews);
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
            org.fuin.porelo.app.@Nullable AgentSignInRuns suppliedSignIns,
            ReadingSweep sweep,
            @Nullable ReviewParts reviews) {
        final PoreloContext context =
                supplied.hostVault() instanceof org.fuin.porelo.app.HostVaultOwner
                        ? supplied
                        : ownedContext(supplied);
        final org.fuin.porelo.app.HostVaultOwner owner =
                (org.fuin.porelo.app.HostVaultOwner) context.hostVault();
        // Where a log's file store is probed for a birth time: directories of the daemon's own, on
        // the stores of the logs, which no task mounts.
        LogIdentity.probingIn(
                context.paths().xdg().state().resolve("birth-probe"),
                context.paths().xdg().runtime().resolve("birth-probe"));
        final VarlinkServer server =
                new VarlinkServer(socket, INTERFACE, peers) {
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
                }.describedBy(ownDescription())
                        .reporting(org.fuin.porelo.app.PoreloVersion.version());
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
                        ? org.fuin.porelo.app.AgentSignInRuns.of(context)
                        : suppliedSignIns,
                sweep,
                reviews == null
                        ? ReviewParts.of(context, new org.fuin.porelo.app.HeldRuns())
                        : reviews);
        return server;
    }

    /**
     * Registers every area's methods on a server: the person's socket takes them all, a task's MCP
     * socket only those its project's file allows ({@link McpTaskSockets}).
     *
     * @param server Where.
     * @param context The machine.
     * @param inventory The one task inventory.
     * @param control The one task control.
     * @param signIns The daemon's one sign-in registry.
     * @param sweep What releases this server's kept readings once their keep time has passed.
     * @param reviews The daemon's one set of the review's parts.
     */
    static void register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            org.fuin.porelo.app.AgentSignInRuns signIns,
            ReadingSweep sweep,
            ReviewParts reviews) {
        // Each area registers its own methods, from its own file.
        TaskMethods.register(server, context, inventory, control, signIns, sweep, reviews);
        ProjectMethods.register(server, context, inventory, control);
        EgressMethods.register(server, context, inventory, control);
        VaultMethods.register(server, context, inventory, control);
        // The review's parts, the same the command line and a pass by hand use.
        GateMethods.register(
                server,
                context,
                inventory,
                control,
                sweep,
                org.fuin.porelo.app.CommentIntake.Parts.of(context),
                reviews);
        AgentMethods.register(server, context, inventory, control, signIns);
        MessagingMethods.register(server, context, inventory, control, sweep);
        MachineMethods.register(server, context, inventory, control);
        EventMethods.register(server, context, inventory, control);
    }

    static PoreloContext ownedContext(PoreloContext context) {
        return context.withHostVault(
                new org.fuin.porelo.app.HostVaultOwner(
                        org.fuin.porelo.app.MessageWatch::dropVaultCache));
    }

    record Watches(
            PoreloContext context,
            org.fuin.porelo.app.UpstreamWatch upstream,
            org.fuin.porelo.app.MessageWatch mail,
            ReviewParts reviews)
            implements AutoCloseable {
        @Override
        public void close() {
            try {
                mail.close();
                upstream.close();
            } finally {
                ((org.fuin.porelo.app.HostVaultOwner) context.hostVault()).close();
            }
        }
    }

    static Watches watches(
            PoreloContext supplied, java.time.Duration every, java.time.Duration messages) {
        final PoreloContext context = ownedContext(supplied);
        // The daemon's one run record: the message pass, every socket's Start, Stop and Remove
        // and every release read and change the same runs.
        final ReviewParts reviews = ReviewParts.of(context, new org.fuin.porelo.app.HeldRuns());
        return new Watches(
                context,
                new org.fuin.porelo.app.UpstreamWatch(context, every),
                new org.fuin.porelo.app.MessageWatch(
                        context,
                        messages,
                        org.fuin.porelo.app.TaskReviewReplies.of(context),
                        reviews.intake()),
                reviews);
    }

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
            context.podman().startNamespace();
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
                    new org.fuin.porelo.app.TaskControl(taskSockets.context())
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
    static final java.util.Set<String> TASK_SOCKET_ONLY = java.util.Set.of(McpTaskSockets.PLANNER);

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
     * Returns the interface description, read from porelo-wire, which carries it for clients too.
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
        // order is the list's porelo-wire carries beside them.
        return TasksContract.description();
    }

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
     * Returns a list of strings a call carried, empty when it carried none.
     *
     * @param parameters What the call carried.
     * @param name Parameter to read.
     * @return The values, never {@code null}.
     */
    static List<String> strings(Map<String, Object> parameters, String name) {
        if (!(parameters.get(name) instanceof List<?> values)) {
            return List.of();
        }
        return values.stream().map(String::valueOf).toList();
    }

    /**
     * Returns the project file a call names, refusing a call that names none.
     *
     * <p><strong>A name, not a path.</strong> A client cannot see this machine's filesystem, so it
     * has no path to invent - and which project a call is about must not depend on a directory.
     * Where the file comes from is the machine's answer, and it prefers the one it verified.
     *
     * @param parameters What the call carried.
     * @param context The machine.
     * @return The project file.
     */
    static Path projectFile(Map<String, Object> parameters, PoreloContext context) {
        final String name = text(parameters, "project");
        if (name.isEmpty()) {
            throw new VarlinkException(INTERFACE + ".ProjectRequired", Map.of());
        }
        try {
            return org.fuin.porelo.app.ProjectSource.require(context, name);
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
            Map<String, Object> parameters, PoreloContext context) {
        final Project project = GateSupport.project(projectFile(parameters, context));
        return GateSupport.alreadyUpstream(context, project, gateRepository(parameters, project));
    }

    /**
     * Returns the repository whose gate a call names; every gate a call opens is that one's.
     *
     * @param parameters The call's parameters.
     * @param project The project the call names.
     * @return The repository named, or the project's own.
     */
    static org.fuin.porelo.core.project.Repository gateRepository(
            Map<String, Object> parameters, Project project) {
        return GateSupport.repository(project, text(parameters, "repository"));
    }

    static GitGate gate(Map<String, Object> parameters, PoreloContext context) {
        // Only a task's start makes a mirror. A call here only reads or forwards: cloning from the
        // upstream reached out where a host must not, once per repository a view asked about.
        final GitGate gate = opened(parameters, context);
        GateSupport.held(gate);
        return gate;
    }

    /** Builds the gate a call names, making nothing: its mirror may not be there. */
    static GitGate opened(Map<String, Object> parameters, PoreloContext context) {
        final Project project = GateSupport.project(projectFile(parameters, context));
        final String upstream = address(parameters, "upstream");
        final GitGate gate =
                GateSupport.gate(
                        context,
                        project,
                        gateRepository(parameters, project),
                        upstream.isEmpty() ? null : upstream,
                        null);
        return gate;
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
     * Returns the log file of one task, or {@code null} when there is no such thing.
     *
     * <p>The name is checked against the files that are actually there rather than resolved as a
     * path: a client is not this process, and {@code ../../etc/passwd} is a log name until
     * something refuses it.
     *
     * @param context Where the paths come from.
     * @param task Container name.
     * @param log File name within the task's state directory.
     * @return The file, or {@code null}.
     */
    static @Nullable Path logOf(PoreloContext context, String task, String log) {
        // The same rule the listing uses, so a client is never offered a file this refuses.
        if (!ContainerName.isTask(task)
                || log.isEmpty()
                || !org.fuin.porelo.app.TaskInventory.isLog(log)
                || log.contains("/")
                || log.contains("..")) {
            return null;
        }
        final Path file = context.paths().tasks().containerState(task).resolve(log);
        // Not through a link: one in the state directory would make a file elsewhere a log.
        return Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS) ? file : null;
    }

    /**
     * What one read of a log returned, and where to carry on from.
     *
     * @param lines The lines read, without their line ends.
     * @param starts Where each of them starts.
     * @param start Where the read began: where it was asked, or 0 for a log that shrank.
     * @param position Where the next read goes on.
     */
    record Chunk(List<String> lines, List<Long> starts, long start, long position) {}

    /**
     * Reads what a log has gained since the last read.
     *
     * <p>By position rather than by watching the file: a log is appended to by another process
     * entirely - a helper Porelo started - and the cheapest correct answer to "what is new" is how
     * much longer it got. A file that shrank was rotated or replaced, and is read from the start.
     *
     * @param log The file.
     * @param from Where the previous read stopped.
     * @return The new lines and the new position.
     */
    /**
     * Returns where the last lines of a log start, read back from its end in blocks.
     *
     * <p>A client following a log asked for it from its first line, and a log of 53 MB crossed the
     * socket before anything was shown: the interface closed under it. A newline that ends the file
     * ends the last line and starts none.
     *
     * @param log The file.
     * @param lines How many lines from the end.
     * @return The byte position of the first of them; the file's size for none, its start when it
     *     holds fewer.
     */
    static long startOfLast(Path log, int lines) {
        try (java.nio.channels.FileChannel file = opened(log)) {
            return LogPages.startOfLast(LogPages.of(file), lines);
        } catch (java.io.IOException ex) {
            return 0;
        }
    }

    /**
     * Opens a log once for one read, never through a link: {@link #logOf} looked at the name
     * before, and a link put there since is refused rather than followed to a file elsewhere. The
     * size and the bytes are then those of what was opened.
     */
    private static java.nio.channels.FileChannel opened(final Path log) throws java.io.IOException {
        return java.nio.channels.FileChannel.open(
                log,
                java.nio.file.StandardOpenOption.READ,
                java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }

    static Chunk read(Path log, long from) {
        try (java.nio.channels.FileChannel file = opened(log)) {
            final LogPages.Bytes bytes = LogPages.of(file);
            final long size = bytes.end();
            final long start = size < from ? 0 : from;
            if (size == start) {
                return new Chunk(List.of(), List.of(), start, start);
            }
            final byte[] buffer = new byte[(int) Math.min(size - start, MAX_CHUNK)];
            bytes.read(start, buffer, buffer.length);
            // Counted in bytes, never by encoding decoded text again: a byte that is not UTF-8
            // decodes to a character that encodes longer, and the position then lay past the
            // end of the file.
            int end = buffer.length - 1;
            while (end >= 0 && buffer[end] != '\n') {
                end--;
            }
            if (end < 0) {
                // A partial last line is left for the next read - unless the whole read was
                // one, which no later read could pass either: then it goes as it is.
                if (buffer.length < MAX_CHUNK) {
                    return new Chunk(List.of(), List.of(), start, start);
                }
                // Cut at the start of a character, never inside one: its rest is the next read's.
                final int cut = characterStart(buffer);
                return new Chunk(
                        List.of(
                                new String(
                                        buffer, 0, cut, java.nio.charset.StandardCharsets.UTF_8)),
                        List.of(start),
                        start,
                        start + cut);
            }
            final List<Long> starts = new java.util.ArrayList<>();
            starts.add(start);
            for (int i = 0; i < end; i++) {
                if (buffer[i] == '\n') {
                    starts.add(start + i + 1);
                }
            }
            final String text = new String(buffer, 0, end, java.nio.charset.StandardCharsets.UTF_8);
            return new Chunk(
                    List.of(text.split("\n", -1)), List.copyOf(starts), start, start + end + 1);
        } catch (java.io.IOException ex) {
            return new Chunk(List.of(), List.of(), from, from);
        }
    }

    /**
     * Returns where a run of bytes may be cut so that no UTF-8 character is split: its length when
     * its last character is whole, else where that character starts. Bytes that are no UTF-8 are
     * cut where they end.
     */
    static int characterStart(final byte[] bytes) {
        int lead = bytes.length - 1;
        while (lead > 0 && bytes.length - lead < 4 && (bytes[lead] & 0xC0) == 0x80) {
            lead--;
        }
        if (lead < 0) {
            return bytes.length;
        }
        final int first = bytes[lead] & 0xFF;
        final int size = first >= 0xF0 ? 4 : first >= 0xE0 ? 3 : first >= 0xC0 ? 2 : 1;
        return lead > 0 && lead + size > bytes.length ? lead : bytes.length;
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
     * <p>Separated from the call so the key resolution can be exercised: the interesting case is a
     * vault written before credentials were keyed by provider, which no fixture of an empty vault
     * reaches. A test that only saw an empty vault would pass whether this used the resolved key or
     * the provider's own name, because there they are the same string.
     *
     * @param provider The provider.
     * @param stored What the vault holds, by name.
     * @param legacyAgent An agent whose own name this provider's credential may still be under, or
     *     {@code null} when there is none.
     * @return The row, carrying no credential value.
     */
    static Map<String, Object> provider(
            org.fuin.porelo.agent.api.ProviderDefinition provider,
            Map<String, org.fuin.porelo.vault.VaultEntry> stored,
            @org.jspecify.annotations.Nullable String legacyAgent) {
        return org.fuin.porelo.app.ProviderInventory.row(provider, stored, legacyAgent);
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

    static org.fuin.porelo.app.Mailbox mailboxOf(
            PoreloContext context, Map<String, Object> parameters) {
        final String task = text(parameters, "task");
        if (!org.fuin.porelo.runtime.ContainerName.isTask(task)) {
            // '' and '..' resolved to directories that exist; a name that is no task's is answered
            // as one.
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
        final org.fuin.porelo.app.Mailbox mailbox =
                new org.fuin.porelo.app.Mailbox(context.paths().messaging().mailbox(task));
        if (!mailbox.exists()) {
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
        return mailbox;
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
                        : org.fuin.porelo.app.VaultShare.held(context.paths());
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
        return org.fuin.porelo.app.Destination.declared(context.paths().xdg().data()).stream()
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
            org.fuin.porelo.app.Destination destination,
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

    static Map<String, String> credentials(Map<String, Object> parameters) {
        final Map<String, String> credentials = new LinkedHashMap<>();
        if (parameters.get("credentials") instanceof Map<?, ?> named) {
            named.forEach(
                    (entry, destination) ->
                            credentials.put(String.valueOf(entry), String.valueOf(destination)));
        }
        return credentials;
    }

    /**
     * Reads the values a call hands in, each with its origin as the client says it: the client read
     * them where its person is, from a form, a file or its own environment.
     *
     * @param parameters The call's parameters.
     * @return Each value with its origin; empty when the call names none.
     */
    static Map<String, org.fuin.porelo.core.project.Parameters.Given> values(
            Map<String, Object> parameters) {
        final Map<String, org.fuin.porelo.core.project.Parameters.Given> values =
                new LinkedHashMap<>();
        if (parameters.get("parameters") instanceof Map<?, ?> named) {
            named.forEach(
                    (name, value) -> {
                        if (value instanceof Map<?, ?> fields) {
                            final Object origin = fields.get("origin");
                            values.put(
                                    String.valueOf(name),
                                    new org.fuin.porelo.core.project.Parameters.Given(
                                            String.valueOf(fields.get("value")),
                                            origin == null || String.valueOf(origin).isBlank()
                                                    ? "client"
                                                    : String.valueOf(origin)));
                        }
                    });
        }
        return values;
    }

    /**
     * Returns the name an unnamed start gets and the note that says its first choice was held.
     *
     * @param parameters The start's parameters.
     * @param context The machine.
     * @return The name and its note, or {@code null} when the start names its task or has no
     *     repository to name one after.
     */
    static org.fuin.porelo.app.TaskNames.@Nullable Chosen unnamed(
            Map<String, Object> parameters, PoreloContext context) {
        if (!text(parameters, "task").isEmpty()) {
            return null;
        }
        final String repository =
                key(projectFile(parameters, context), text(parameters, "repository"));
        final boolean allRepositories = flag(parameters, "allRepositories");
        if (allRepositories && repository.isEmpty()) {
            return org.fuin.porelo.app.TaskNames.choose(
                    context, text(parameters, "project"), TaskLaunch.ALL_REPOSITORIES_TASK);
        }
        return repository.isEmpty()
                ? null
                : org.fuin.porelo.app.TaskNames.choose(
                        context, text(parameters, "project"), repository);
    }

    static TaskLaunch.Request request(Map<String, Object> parameters, PoreloContext context) {
        return request(parameters, context, unnamed(parameters, context));
    }

    /**
     * Returns the request a start makes, named by the choice already made for it.
     *
     * @param parameters The start's parameters.
     * @param context The machine.
     * @param unnamed What {@link #unnamed} chose for this start, once, or {@code null}.
     * @return The request.
     */
    static TaskLaunch.Request request(
            Map<String, Object> parameters,
            PoreloContext context,
            org.fuin.porelo.app.TaskNames.@Nullable Chosen unnamed) {
        final String task = text(parameters, "task");
        final Path projectFile = projectFile(parameters, context);
        final String repository = repositoryKey(projectFile, parameters);
        final boolean allRepositories = flag(parameters, "allRepositories");
        return new TaskLaunch.Request(
                taskName(parameters, unnamed),
                // A name, resolved here rather than taken as a path. The machine prefers the file
                // it verified; a client has no filesystem here to point at one.
                projectFile,
                empty(parameters, "agent"),
                empty(parameters, "provider"),
                empty(parameters, "credentialType"),
                Objects.requireNonNullElse(
                        org.fuin.porelo.wire.varlink.VarlinkNumbers.intParameter(
                                parameters, "tokenHours"),
                        8),
                address(parameters, "upstream").isEmpty() ? null : address(parameters, "upstream"),
                flag(parameters, "noGate"),
                flag(parameters, "dryRun"),
                text(parameters, "clearance").isEmpty() ? "prompt" : text(parameters, "clearance"),
                // Inverted: the contract asks whether to REMOVE, and the request records whether to
                // keep. The default flipped with the verb - what a caller reaches for first used to
                // destroy what it had just made.
                !flag(parameters, "rm"),
                // The same vocabulary the CLI uses, taken from the caller rather than guessed at: a
                // task started over the socket is as much a shell, a session or an unattended run
                // as one started at the machine, and it has to say which afterwards.
                org.fuin.porelo.wire.TaskMode.parse(
                        text(parameters, "mode"),
                        empty(parameters, "prompt") == null
                                ? org.fuin.porelo.wire.TaskMode.SHELL
                                : org.fuin.porelo.wire.TaskMode.UNATTENDED),
                empty(parameters, "prompt"),
                empty(parameters, "model"),
                org.fuin.porelo.wire.varlink.VarlinkNumbers.intParameter(parameters, "maxTurns"),
                minutes(parameters),
                // Not defaulted here. A project is a unit of work over one or more repositories,
                // and a client that does not say which one the task is for gets the same refusal
                // the CLI gives, naming what there is to choose from.
                repository,
                credentials(parameters),
                values(parameters),
                empty(parameters, "branch"),
                // Absent leaves it to the project file, as at the command line.
                subagents(parameters),
                org.fuin.porelo.app.TaskBase.named(empty(parameters, "from")),
                // The task whose MCP socket the call came over, never a field of the call.
                McpTaskSockets.caller(),
                // The caller's own word only: a name the MCP endpoint settled for it is none.
                task.isEmpty() || parameters.get(UNNAMED) instanceof Own ? null : task,
                shortName(parameters),
                allRepositories,
                work(parameters),
                // Refused by the launch with exitCode 64 when it is no file's name.
                resultName(parameters),
                flag(parameters, "readOnly"),
                // Refused by the launch with exitCode 64 past its bounds, as the name above.
                givenFiles(parameters),
                // Refused by the launch with exitCode 64 when the agent does not list it.
                effort(parameters),
                flag(parameters, "stopOnExit"),
                flag(parameters, "endWithAgent"));
    }

    /**
     * Returns the name a start's task runs under, as Start and CanStart both name it.
     *
     * @param parameters The call's parameters.
     * @param unnamed What {@link #unnamed} chose for it, or {@code null}.
     * @return The name given, else the one chosen, else {@code shell}.
     */
    static String taskName(
            Map<String, Object> parameters,
            org.fuin.porelo.app.TaskNames.@Nullable Chosen unnamed) {
        final String task = text(parameters, "task");
        // Unnamed: after its repository, or after reading them all, as at the command line.
        return !task.isEmpty() ? task : unnamed == null ? "shell" : unnamed.name();
    }

    /**
     * Returns the repository a start names, by its key, as Start and CanStart both read it.
     *
     * @param projectFile The start's project file.
     * @param parameters The call's parameters.
     * @return The key, or {@code null} when the start names none.
     */
    static @Nullable String repositoryKey(Path projectFile, Map<String, Object> parameters) {
        final String repository = key(projectFile, text(parameters, "repository"));
        return repository.isEmpty() ? null : repository;
    }

    /**
     * The issues and phases a start or its question names: a list of them, or one pair as an older
     * client sends it.
     *
     * @param parameters The call's parameters.
     * @return The work, or {@code null} when none was given; refused or not by its own rule.
     * @throws VarlinkException {@code InvalidParameter} for a value that is neither, or a pair
     *     whose issue or phase is no string.
     */
    static org.fuin.porelo.app.@Nullable TaskWorkList work(Map<String, Object> parameters) {
        try {
            return org.fuin.porelo.app.TaskWorkList.of(parameters.get("work"));
        } catch (IllegalArgumentException ex) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "work"));
        }
    }

    /**
     * The reasoning effort a start asks for: a string or nothing, never another value.
     *
     * @param parameters The call's parameters.
     * @return The effort, or {@code null} when none was given.
     * @throws VarlinkException {@code InvalidParameter} for a value that is no string.
     */
    static @Nullable String effort(Map<String, Object> parameters) {
        final Object given = parameters.get("effort");
        if (given == null) {
            return null;
        }
        if (!(given instanceof String effort)) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "effort"));
        }
        return effort;
    }

    /**
     * The files a start gives its task: a map of strings to strings or nothing, never another
     * value.
     *
     * @param parameters The call's parameters.
     * @return File name to text, in the order sent; empty when none are given.
     */
    static Map<String, String> givenFiles(Map<String, Object> parameters) {
        final Object value = parameters.get("given");
        if (value == null) {
            return Map.of();
        }
        final VarlinkException invalid =
                new VarlinkException(
                        "org.varlink.service.InvalidParameter", Map.of("parameter", "given"));
        if (!(value instanceof Map<?, ?> files)) {
            throw invalid;
        }
        final Map<String, String> given = new java.util.LinkedHashMap<>();
        for (final Map.Entry<?, ?> each : files.entrySet()) {
            if (!(each.getKey() instanceof String name)
                    || !(each.getValue() instanceof String text)) {
                throw invalid;
            }
            given.put(name, text);
        }
        return given;
    }

    /** The name of the file a start hands back: a string or nothing, never another value. */
    static @Nullable String resultName(Map<String, Object> parameters) {
        final Object value = parameters.get("result");
        if (value == null || value instanceof String) {
            return (String) value;
        }
        throw new VarlinkException(
                "org.varlink.service.InvalidParameter", Map.of("parameter", "result"));
    }

    /**
     * The parameter the MCP endpoint adds to a start whose name it settled. No varlink identifier
     * and not in the contract; a caller that sent it would only lose its own name from the row.
     */
    static final String UNNAMED = ".unnamed";

    /**
     * A value Porelo itself put under a key beginning with a dot; a caller's JSON never makes one.
     *
     * @param value What Porelo put there.
     */
    record Own(Object value) {}

    /** The line a start without a name carries when its first name was held; never a caller's. */
    static final String NAME_NOTE = ".nameNote";

    /**
     * Returns the key of the repository a start names, by key or by full name, so an unnamed task
     * is named as CanStart names it. A name the project lacks is kept, for the start to refuse.
     */
    static String key(final Path projectFile, final String repository) {
        if (repository.isEmpty()) {
            return repository;
        }
        try {
            return org.fuin.porelo.app.GateSupport.repository(
                            org.fuin.porelo.core.project.ProjectReader.read(projectFile),
                            repository)
                    .name();
        } catch (final RuntimeException ex) {
            return repository;
        }
    }

    /**
     * Returns the number of subagents a start asks for.
     *
     * @param parameters The call's parameters.
     * @return The number, or {@code null} when none was given.
     * @throws VarlinkException If one was given that is no whole number from 0 up, which Start
     *     refuses before it gets here ({@link #subagentsRefused}).
     */
    static @Nullable Integer subagents(Map<String, Object> parameters) {
        final Object given = parameters.get("subagents");
        if (given == null) {
            return null;
        }
        final Integer subagents = org.fuin.porelo.agent.api.SubagentLimit.wholeNumber(given);
        if (subagents == null) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "subagents"));
        }
        return subagents;
    }

    /**
     * Returns why a Start without an agent is wrong use, in the words the command line says it
     * with, or {@code null} when it is none: such a start names nothing only an agent or a right
     * uses, and its mode is SHELL or none.
     *
     * @param parameters The call's parameters.
     * @return The refusal, or {@code null}.
     */
    static @Nullable String noAgentRefused(Map<String, Object> parameters) {
        final Object given = parameters.get("noAgent");
        if (given != null && !(given instanceof Boolean)) {
            return "noAgent takes true or false";
        }
        if (!Boolean.TRUE.equals(given)) {
            return null;
        }
        final java.util.List<String> named = new java.util.ArrayList<>();
        for (final String each :
                java.util.List.of(
                        "agent",
                        "provider",
                        "credentialType",
                        "prompt",
                        "model",
                        "effort",
                        "subagents",
                        "credentials",
                        "waitForSignIn",
                        "maxTurns",
                        "result",
                        "tokenHours")) {
            final Object value = parameters.get(each);
            if (value != null
                    && !Boolean.FALSE.equals(value)
                    && !(value instanceof Map<?, ?> map && map.isEmpty())) {
                named.add(each);
            }
        }
        if (Boolean.TRUE.equals(parameters.get("endWithAgent"))) {
            named.add("endWithAgent");
        }
        if (parameters.get("rights") instanceof java.util.List<?> rights && !rights.isEmpty()) {
            named.add("rights");
        }
        final Object mode = parameters.get("mode");
        if (mode != null && !"SHELL".equals(mode)) {
            named.add("mode " + mode);
        }
        return named.isEmpty()
                ? null
                : "noAgent starts no agent and holds no right, so it takes no "
                        + String.join(", ", named);
    }

    /**
     * Says why a start's number of subagents is refused, as the command line refuses it.
     *
     * @param parameters The call's parameters.
     * @return The refusal, or {@code null} when none was given or it is a whole number from 0 up.
     */
    static @Nullable String subagentsRefused(Map<String, Object> parameters) {
        final Object given = parameters.get("subagents");
        if (given == null || org.fuin.porelo.agent.api.SubagentLimit.wholeNumber(given) != null) {
            return null;
        }
        // Read as a lower whole number, or dropped for the project file's, it would bound the agent
        // to something nobody asked for.
        return "subagents takes a whole number from 0 to "
                + org.fuin.porelo.agent.api.SubagentLimit.MOST
                + ", not "
                + (given instanceof String text ? "'" + text + "'" : given);
    }

    /**
     * Returns the time limit a start gives its run.
     *
     * @param parameters The call's parameters.
     * @return The minutes, {@link TaskLaunch#DEFAULT_MINUTES} only when none was given.
     * @throws VarlinkException If one was given that is no whole number from 1 up, which Start
     *     refuses before it gets here ({@link #minutesRefused}).
     */
    static int minutes(Map<String, Object> parameters) {
        final Object given = parameters.get("minutes");
        if (given == null) {
            return TaskLaunch.DEFAULT_MINUTES;
        }
        final Integer minutes = org.fuin.porelo.app.RunLimit.wholeMinutes(given);
        if (minutes == null) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "minutes"));
        }
        return minutes;
    }

    /**
     * Says why a start's time limit is refused, in the words the command line refuses it with.
     *
     * @param parameters The call's parameters.
     * @return The refusal, or {@code null} when none was given or it is a whole number from 1 up.
     */
    static @Nullable String minutesRefused(Map<String, Object> parameters) {
        final Object given = parameters.get("minutes");
        if (given == null) {
            return null;
        }
        // Clamped, cut to a whole number or dropped for the default, it bounded the run to
        // something nobody asked for; zero or less ended it before it began.
        final String refused = org.fuin.porelo.app.RunLimit.refusal(given);
        return refused == null ? null : "minutes " + refused;
    }

    /** Keeps an explicitly empty short spelling available for the shared validator to refuse. */
    static @Nullable String shortName(Map<String, Object> parameters) {
        final Object value = parameters.get("short");
        if (value == null) return null;
        if (value instanceof String name) return name;
        throw new VarlinkException(
                "org.varlink.service.InvalidParameter", Map.of("parameter", "short"));
    }

    /**
     * Reads an optional string parameter as {@code null} rather than as the empty string.
     *
     * @param parameters The call's parameters.
     * @param name Parameter to read.
     * @return Its value, or {@code null} when it was not given.
     */
    static @org.jspecify.annotations.Nullable String empty(
            Map<String, Object> parameters, String name) {
        final String value = text(parameters, name);
        return value.isEmpty() ? null : value;
    }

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
     * Returns one credential record as plain values, with whether its value is there.
     *
     * <p>Built from the listing rather than by hand, so a record answered by one method and the
     * same record answered by another cannot drift.
     *
     * @param declarations Where the records are.
     * @param credential The one to describe.
     * @return The record, never its secret.
     */
    static Map<String, Object> connectionAsMap(
            org.fuin.porelo.app.CredentialDeclarations declarations,
            org.fuin.porelo.core.credential.Credential credential) {
        return declarations.asMaps().stream()
                .filter(
                        row ->
                                credential.match().equals(row.get("match"))
                                        && credential.purpose().equals(row.get("purpose")))
                .findFirst()
                .orElseGet(
                        () -> {
                            // Not in the file: a credential found by the names a git URL implies.
                            // It is real and usable, and saying nothing about it would make an
                            // interface show "no credential" for a machine that has one.
                            final Map<String, Object> row = new java.util.LinkedHashMap<>();
                            row.put("id", credential.id());
                            row.put("kind", credential.kind().name());
                            row.put("match", credential.match());
                            row.put("user", credential.user() == null ? "" : credential.user());
                            row.put("purpose", credential.purpose());
                            row.put("source", credential.source().name());
                            row.put("protected", credential.protectedHere());
                            // Asked, not assumed. This branch is for a record that is not in the
                            // file - one found by the names a git URL implies, or one being dry-run
                            // before it exists - and answering 'true' for both made a dry run say
                            // MISSING_VALUE and 'present: true' in the same breath.
                            row.put("present", declarations.holdsValue(credential));
                            row.put(
                                    "expires",
                                    credential.expires() == null ? "" : credential.expires());
                            return row;
                        });
    }

    /**
     * Returns a project's row, with its conversation when it has one.
     *
     * @param context Where the state is.
     * @param summary The project.
     * @return The row.
     */
    static Map<String, Object> projectRow(
            PoreloContext context,
            ProjectInventory.Summary summary,
            org.fuin.porelo.app.ProjectHosts hosts) {
        final Map<String, Object> row = summary.asMap();
        // Left out where this machine cannot say, never "" for unknown.
        final String host = hosts.of(summary.name());
        if (host != null) {
            row.put("host", host);
        }
        // A carried project not taken here has the host's room; a file that does not read says so.
        final Map<String, Object> messages =
                org.fuin.porelo.app.Conversations.ofProject(
                        context, summary, org.fuin.porelo.app.OrganizationProjects.HOST_FILES);
        if (messages == null) {
            return row;
        }
        final Map<String, Object> with = new LinkedHashMap<>(row);
        with.put("messages", messages);
        return with;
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
            project = org.fuin.porelo.app.GateSupport.byName(context, name);
        } catch (RuntimeException ex) {
            throw new VarlinkException(INTERFACE + ".NoSuchProject", Map.of("project", name));
        }
        if (project.mail().conversations().isEmpty()) {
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
                    org.fuin.porelo.app.HostKey.loadOrCreate(
                            context.paths().messaging().messageKey(), principal);
            final String line = org.fuin.porelo.app.HostKey.allowedSignersLine(key, principal);
            final String publicKey = line.substring(line.indexOf(' ') + 1);
            final String fingerprint = org.fuin.porelo.app.SignedBy.fingerprintOf(publicKey);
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

    static String text(Map<String, Object> parameters, String name) {
        final Object value = parameters.get(name);
        return value instanceof String string ? string : "";
    }

    /**
     * Reads a parameter that becomes an argument of another program - a URL, an upstream, a host -
     * refusing one that would be read there as an option.
     *
     * <p>git and ssh-keyscan take these as positional arguments, and a value starting with a dash
     * is an option to them: {@code --upload-pack=...} is a command git runs.
     *
     * @param parameters What the call carried.
     * @param name Parameter to read.
     * @return Its value, or "" when absent.
     * @throws VarlinkException {@code InvalidParameter} for a value that starts with a dash.
     */
    static String address(Map<String, Object> parameters, String name) {
        final String value = text(parameters, name);
        if (value.startsWith("-")) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", name));
        }
        return value;
    }

    /**
     * Reads a boolean parameter, treating anything else as false.
     *
     * @param parameters What the call carried.
     * @param name Parameter to read.
     * @return Its value, or {@code false}.
     */
    /**
     * Reads an optional string parameter, answering {@code null} when it was not given.
     *
     * <p>Distinct from {@link #text}, which answers "". Here the difference carries meaning: no
     * agent named means "the only one installed", while an empty name is a name nothing matches.
     *
     * @param parameters What the call carried.
     * @param name Parameter to read.
     * @return Its value, or {@code null}.
     */
    @org.jspecify.annotations.Nullable
    static String absent(Map<String, Object> parameters, String name) {
        return parameters.get(name) instanceof String string && !string.isBlank() ? string : null;
    }

    static boolean flag(Map<String, Object> parameters, String name) {
        return Boolean.TRUE.equals(parameters.get(name));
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
     * <p><strong>It used to ignore every argument and run.</strong> So {@code porelod --help}
     * started a daemon - reported by the interface agent on 2026-09-12, after asking a binary what
     * it does left a second Porelo listening on that account's runtime socket. Anything a person
     * types to find out what something is must not be the thing that starts it.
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
        // the first recognized option meant '--version --deamon' printed a version and exited 0,
        // reporting success for a command line that contains a mistake.
        for (final String argument : args) {
            if (!java.util.List.of("--help", "-h", "--version", "-V").contains(argument)) {
                // Refused rather than ignored. An argument somebody meant, spelled wrong, used to
                // start a daemon that did not do the thing they asked for.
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
        out.println("porelod " + org.fuin.porelo.app.PoreloVersion.version());
        out.flush();
        return 0;
    }

    public static void main(final String[] args) {
        // First of all: where it applies, this process is replaced by itself in the AppArmor
        // profile a task's socket peer must wear, and nothing done before would survive it.
        org.fuin.porelo.app.AppArmorEntry.enter();
        // Before anything is written or started: the mirrors and everything else this writes are
        // this account's alone, whatever umask the service manager gave it.
        try {
            org.fuin.porelo.core.hardening.OwnerOnlyFiles.fromNowOn();
        } catch (final RuntimeException ex) {
            System.err.println("porelod: " + ex.getMessage());
            System.err.flush();
            System.exit(70);
        }
        org.fuin.porelo.app.HostForgeAddress.install();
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
            System.err.println("porelod: " + ex.getMessage());
            System.err.flush();
            System.exit(70);
        }
        // Started here and not in serving(): this is the one thing the daemon does that reaches the
        // network on its own, and nothing in a test should do that by existing.
        final java.time.Duration every = org.fuin.porelo.app.UpstreamWatch.interval(System::getenv);
        // Messages move because this goes and looks: the daemon binds no network interface, so
        // nothing can be pushed to it. Started here for the same reason as the upstream watch -
        // nothing in a test should walk a machine's mailboxes by existing.
        final java.time.Duration messages =
                org.fuin.porelo.app.MessageWatch.interval(System::getenv);
        final PoreloContext context = PoreloContext.real();
        // Before anything starts: a misspelt or bad setting stops here, named, rather than leaving
        // a limit at a value the person did not choose.
        try {
            context.account();
        } catch (IllegalArgumentException | java.io.UncheckedIOException ex) {
            System.err.println("porelod: " + ex.getMessage());
            System.err.flush();
            System.exit(78);
        }
        // A daemon that ended in the middle of deriving a host key's public half left a copy of
        // that key behind: gone before anything else runs.
        org.fuin.porelo.app.HostIdentity.clearDerivations(context.paths());
        try (Watches watches = watches(context, every, messages)) {
            final PoreloContext owned = watches.context();
            final Path socket = owned.paths().daemonSocket();
            final var upstream = watches.upstream();
            final var mail = watches.mail();
            final org.fuin.porelo.app.AgentSignInRuns signIns =
                    org.fuin.porelo.app.AgentSignInRuns.of(owned);
            try (VarlinkServer server =
                            serving(
                                    owned,
                                    socket,
                                    org.fuin.porelo.core.process.SocketPeer::read,
                                    signIns,
                                    new ReadingSweep(owned.limits().polling(ReadingSweep.EVERY)),
                                    watches.reviews());
                    McpTaskSockets taskSockets =
                            new McpTaskSockets(owned, signIns, watches.reviews())) {
                // A task's start asks for its MCP socket through this; nothing else installs one.
                org.fuin.porelo.app.McpDaemonSockets.install(taskSockets);
                // On this thread, before anything that could call podman beside it is started.
                firstPodmanCall(owned, System.out);
                // A task still running keeps its porelo-mcp, pointed at a socket the daemon before
                // this one unlinked: each gets it back at the same path, or is ended.
                reopenTaskSockets(taskSockets, System.out);
                // try-with-resources does not run for a signal, and a signal is how a daemon
                // normally
                // ends - systemctl stop, a kill, a terminal closing. Without this the socket file
                // outlived the process that bound it, and an interface met a name that answers
                // nothing:
                // it connects, is refused, and cannot tell that from a daemon still starting.
                // SIGKILL
                // still leaves it, and nothing can change that; the next start unlinks a socket it
                // has
                // proved nobody is listening on.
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
                // A run started here waits here, and its agent outlives a restart of this daemon:
                // at this start and once a minute, a run that ended while nothing waited on it is
                // settled, and one whose limit passed is ended as its own wait would have ended
                // it. Settled before anything reads which tasks a restart interrupted.
                final org.fuin.porelo.app.RunLimitWatch runs =
                        new org.fuin.porelo.app.RunLimitWatch(
                                owned,
                                owned.limits().polling(org.fuin.porelo.app.RunLimitWatch.INTERVAL),
                                line -> {
                                    System.out.println("porelod: " + line);
                                    System.out.flush();
                                });
                runs.settleOnce();
                upstream.start();
                mail.start();
                // A task whose container ended without a stop leaves its room as a stopped one
                // does: at this start, which covers a machine that was off, once a minute, and
                // when the vault opens. Started here for the same reason as the watches: nothing
                // in a test should ask a transport by existing.
                final org.fuin.porelo.app.TaskRoomSweep rooms =
                        new org.fuin.porelo.app.TaskRoomSweep(
                                owned,
                                org.fuin.porelo.app.TaskRoomSweep.INTERVAL,
                                line -> {
                                    System.out.println("porelod: " + line);
                                    System.out.flush();
                                });
                rooms.start();
                runs.start();
                // Both: the watch answers at once where a message is already on this machine, and
                // the
                // timer still goes and asks, because a watch can miss things and a transport that
                // fetches from elsewhere has to be asked rather than waited on.
                final boolean noticing = mail.startNotices();
                // An update replaces this binary and starts nothing: this notices, and has the
                // account's own manager restart the daemon on the new one.
                SelfReplacement.ofThisProcess(owned.runner(), owned.limits()).start();
                System.out.println("porelod listening on " + socket);
                System.out.println(
                        messages.isZero() || messages.isNegative()
                                ? "not moving messages ("
                                        + org.fuin.porelo.app.MessageWatch.INTERVAL_VARIABLE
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
                                        + org.fuin.porelo.app.UpstreamWatch.INTERVAL_VARIABLE
                                        + "=0)"
                                : "measuring how far projects are behind upstream every "
                                        + every.toMinutes()
                                        + " minutes");
                System.out.flush();
                server.run();
            }
        } catch (RuntimeException ex) {
            System.err.println("porelod: " + ex.getMessage());
            System.err.flush();
            System.exit(70);
        }
    }
}
