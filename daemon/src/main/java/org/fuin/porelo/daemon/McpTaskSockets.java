package org.fuin.porelo.daemon;

import java.io.IOException;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.ChildStartAdmission;
import org.fuin.porelo.app.task.ChildStartRecords;
import org.fuin.porelo.app.task.EndpointRights;
import org.fuin.porelo.app.task.McpDaemonSockets;
import org.fuin.porelo.app.task.TaskCallRules;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.task.TaskMethodRights;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.contracts.daemon.taskcontrol.Operation;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.CallerSource;
import org.fuin.porelo.contracts.http.ContractOperation;
import org.fuin.porelo.contracts.http.HttpServer;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.contracts.http.PeerReader;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.core.project.McpEndpoint;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.wire.SocketContext;
import org.jspecify.annotations.Nullable;

/**
 * The per-task daemon sockets {@code porelod} serves a task's {@code porelo-mcp} on, one per task
 * its project's signed file allows an endpoint.
 *
 * <p><strong>The caller is the socket.</strong> Each socket is bound to one task, and every call on
 * it runs as that task: a method that needs its caller is handed {@link Caller.Task} of the
 * socket's task and project, never a field a call carries. So what {@code porelo-mcp} says, or what
 * the agent behind it asks it to say, names no other task.
 *
 * <p><strong>Only what the file allows.</strong> A socket carries the methods the file's {@code
 * mcp.methods} names at the task's last start or resume, {@code Info}, and no other, so a method
 * not named answers {@code MethodNotFound}; each open reads the file again and the served socket
 * takes it; {@code GET /openapi} names the calls it carries at that moment. The section is the
 * project's bound: within it, {@code Start}, {@code Stop}, {@code Done} and {@code Report} are
 * carried only where the task's recorded rights hold {@code start}, {@code stop}, {@code done} and
 * {@code report}, read at each call; a task whose record does not read holds none. A {@code Start}
 * on it is held to the file's limits, gives the started task at most the caller's own workspace,
 * equipment and rights, and records the caller as its parent; a {@code Stop} on it takes only the
 * caller's own, and any other call naming a task only the caller or its own. {@code Pending},
 * {@code Review} and {@code ReviewPage} answer only for the gate push that is the caller's recorded
 * place.
 */
final class McpTaskSockets implements McpDaemonSockets.Opener, AutoCloseable {

    /** The directory under Porelo's runtime directory the sockets lie in. */
    static final String DIRECTORY = "mcp";

    /** What a task's socket is called in it, after the task. */
    static final String SUFFIX = ".daemon.sock";

    /** What a task is called: a container name, which becomes a file name here. */
    private static final java.util.regex.Pattern TASK =
            java.util.regex.Pattern.compile(ContainerName.NAME_PATTERN);

    /** The longest name taken, so its socket's file name fits. */
    private static final int TASK_LENGTH = 208;

    private final PoreloContext context;
    private final TaskInventory inventory;
    private final TaskControl control;
    private final Map<String, Served> open = new ConcurrentHashMap<>();

    /** The calls with a rule of their own, by name. */
    private final Map<String, TaskGuard.Rule> own;

    /** The calls whose answers are cut to the task, by name. */
    private final Map<String, TaskGuard.Cut> cuts;

    /** Decides which task and project a call on a task's socket may name. */
    private final TaskCallRules rules;

    /** One socket, the thread serving it, and what releases its kept readings. */
    private record Served(TaskSocket server, Thread thread, ReadingSweep sweep) {}

    /**
     * What a project's file lets a task's socket carry: the methods refused when the file is read,
     * and whether the file allows a method, asked at each call.
     */
    interface EndpointPolicy {

        /** The file's own rules, {@link TaskRightsPolicy}'s. */
        EndpointPolicy FILE =
                new EndpointPolicy() {
                    @Override
                    public List<String> refusals(final List<String> methods) {
                        return TaskRightsPolicy.refusals(methods);
                    }

                    @Override
                    public boolean allows(final McpEndpoint endpoint, final String method) {
                        return TaskMethodRights.fileAllows(endpoint, method);
                    }
                };

        /**
         * Returns why the methods a file names cannot be carried.
         *
         * @param methods What the file's {@code mcp.methods} names.
         * @return One line per method refused; empty when none is.
         */
        List<String> refusals(List<String> methods);

        /**
         * Tells whether a file's section allows a method.
         *
         * @param endpoint The section as it reads now.
         * @param method The method, without the interface.
         * @return Whether it does.
         */
        boolean allows(McpEndpoint endpoint, String method);
    }

    private final EndpointPolicy policy;

    /** The functions the daemon offers, on each task's socket as on the person's. */
    private final OfferedFunctions functions;

    /**
     * Constructor.
     *
     * @param context The machine.
     */
    McpTaskSockets(final PoreloContext context) {
        this(context, org.fuin.porelo.app.vault.AgentSignInRuns.of(context));
    }

    private final org.fuin.porelo.app.vault.AgentSignInRuns signIns;

    McpTaskSockets(PoreloContext context, org.fuin.porelo.app.vault.AgentSignInRuns signIns) {
        this(context, signIns, ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns()));
    }

    private final ReviewParts reviews;

    /**
     * Constructor over the daemon's one set of the review's parts.
     *
     * @param context The machine.
     * @param signIns The daemon's one sign-in registry.
     * @param reviews The daemon's one set of the review's parts.
     */
    McpTaskSockets(
            PoreloContext context,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReviewParts reviews) {
        this(context, signIns, reviews, EndpointPolicy.FILE);
    }

    /**
     * Constructor over what the daemon holds once, its listing of the tasks too: a task that is
     * gone is forgotten there.
     *
     * @param context The machine.
     * @param signIns The daemon's one sign-in registry.
     * @param reviews The daemon's one set of the review's parts.
     * @param inventory The daemon's one listing of the tasks.
     */
    McpTaskSockets(
            PoreloContext context,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReviewParts reviews,
            TaskInventory inventory) {
        this(context, signIns, reviews, EndpointPolicy.FILE, OfferedFunctions.ALL, inventory);
    }

    /**
     * Constructor over the daemon's one set of the review's parts and what a file lets a socket
     * carry.
     *
     * @param context The machine.
     * @param signIns The daemon's one sign-in registry.
     * @param reviews The daemon's one set of the review's parts.
     * @param policy What a project's file lets a task's socket carry.
     */
    McpTaskSockets(
            PoreloContext context,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReviewParts reviews,
            EndpointPolicy policy) {
        this(context, signIns, reviews, policy, OfferedFunctions.ALL);
    }

    /**
     * Constructor over what a file lets a socket carry and the functions the daemon offers.
     *
     * @param context The machine.
     * @param signIns The daemon's one sign-in registry.
     * @param reviews The daemon's one set of the review's parts.
     * @param policy What a project's file lets a task's socket carry.
     * @param functions The functions the daemon offers.
     */
    McpTaskSockets(
            PoreloContext context,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReviewParts reviews,
            EndpointPolicy policy,
            OfferedFunctions functions) {
        this(context, signIns, reviews, policy, functions, TaskInventory.deriving(context));
    }

    private McpTaskSockets(
            PoreloContext context,
            org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            ReviewParts reviews,
            EndpointPolicy policy,
            OfferedFunctions functions,
            TaskInventory inventory) {
        this.functions = functions;
        this.policy = policy;
        this.reviews = reviews;
        this.signIns = signIns;
        this.context = context;
        this.inventory = inventory;
        final ChildStartRecords records = new ChildStartRecords(context, inventory);
        this.rules = new TaskCallRules(records);
        final GatePlaceRule place = new GatePlaceRule(context);
        this.own =
                Map.of(
                        "Start",
                                new ChildStartRule(
                                        context,
                                        new ChildStartAdmission(records),
                                        new StartInputs(StartInputs.Parts.of(functions))),
                        "Pending", place::pending,
                        "Review", place::review,
                        "ReviewPage", place::reviewPage);
        this.cuts = new TaskAnswerCuts(context).byCall();
        this.control = new TaskControl(context);
    }

    /**
     * Returns the machine the sockets serve.
     *
     * @return It.
     */
    PoreloContext context() {
        return context;
    }

    /**
     * Returns where a task's socket lies.
     *
     * @param task The task.
     * @return {@code $XDG_RUNTIME_DIR/porelo/mcp/<task>.daemon.sock}.
     */
    Path socketOf(final String task) {
        return context.paths().daemonSocket().resolveSibling(DIRECTORY).resolve(task + SUFFIX);
    }

    @Override
    public synchronized Optional<Path> open(final String task, final String project)
            throws IOException {
        if (task.length() > TASK_LENGTH || !TASK.matcher(task).matches()) {
            throw new IOException("'" + task + "' is no task's name");
        }
        final var identity = new TaskIdentities(context).lookup(task, project);
        final var reserved =
                identity instanceof TaskIdentities.Found
                        ? null
                        : new TaskReservations(context).unmade(task);
        if (!(identity instanceof TaskIdentities.Found)
                && !(reserved != null && project.equals(reserved.project()))) {
            throw new IOException(
                    "The identity of " + task + " does not belong to project " + project);
        }
        // Read on every open, the first and each repeated one: a resumed task takes the methods
        // its file allows now. The served socket stays, so a running task's mount keeps its inode.
        final McpEndpoint endpoint;
        try {
            final Optional<McpEndpoint> allowed =
                    ProjectReader.endpoint(
                            org.fuin.porelo.app.account.ProjectSource.require(context, project));
            if (allowed.isEmpty()) {
                close(task);
                return Optional.empty();
            }
            endpoint = allowed.get();
        } catch (ProjectException ex) {
            throw new IOException(ex.getMessage(), ex);
        }
        final List<String> refused = policy.refusals(endpoint.methods());
        if (!refused.isEmpty()) {
            // Refused before anything changes: a served socket keeps what it allowed.
            throw new IOException(
                    "project '" + project + "' cannot give a task an endpoint: " + refused);
        }
        // The container the socket answers for: recorded once the task is made, none before.
        final @Nullable String id =
                identity instanceof TaskIdentities.Found found
                        ? found.identity().recordedId()
                        : null;
        final Served served = open.get(task);
        if (served != null && served.server().takes(project, id)) {
            served.server().allow(endpoint);
            return Optional.of(socketOf(task));
        }
        if (served != null) {
            // Another task of the same name, or another project's: the old socket's connections
            // answer nothing more, and the new task gets a socket of its own.
            close(task);
        }
        final Path socket = socketOf(task);
        final ReadingSweep sweep = new ReadingSweep(context.limits().polling(ReadingSweep.EVERY));
        // Whatever ends this early, an Error too, leaves no sweep on the shared timer.
        boolean opened = false;
        try {
            final TaskSocket server =
                    new TaskSocket(
                            new TaskCallers(
                                    org.fuin.porelo.core.process.SocketPeer::read,
                                    new Caller.Task(project, task),
                                    () -> recordedId(task),
                                    () -> claimed(task, project),
                                    id),
                            endpoint,
                            socket,
                            sweep);
            open.put(task, new Served(server, server.start(), sweep));
            opened = true;
        } finally {
            if (!opened) {
                sweep.close();
            }
        }
        return Optional.of(socket);
    }

    /**
     * Returns the id a task's records name for its container, as its identity reads it: where the
     * running task keeps it, else where it is kept across a reboot.
     *
     * @param task The task's container name.
     * @return The id, or {@code null} when they name none.
     */
    private @Nullable String recordedId(final String task) {
        final String running =
                org.fuin.porelo.wire.Sidecar.recordedId(
                        context.paths().tasks().containerState(task));
        return running != null
                ? running
                : org.fuin.porelo.wire.Sidecar.recordedId(context.paths().tasks().taskRecord(task));
    }

    /**
     * Tells whether a task with no container recorded is still one: its start holds the name, or
     * its identity is found.
     *
     * @param task The task's container name.
     * @param project Its project.
     * @return Whether it is; {@code false} when that cannot be read.
     */
    private boolean claimed(final String task, final String project) {
        if (new TaskIdentities(context).lookup(task, project) instanceof TaskIdentities.Found) {
            return true;
        }
        try {
            final var reserved = new TaskReservations(context).unmade(task);
            return reserved != null && project.equals(reserved.project());
        } catch (IOException | TaskReservations.ContainerNameTaken ex) {
            return false;
        }
    }

    /** How long closing a task's socket waits for its thread to end. */
    static final java.time.Duration THREAD_END = java.time.Duration.ofSeconds(5);

    /**
     * Returns how long closing a task's socket waits for its thread to end.
     *
     * @param limits The factors.
     * @return {@link #THREAD_END} under {@code machines}.
     */
    static java.time.Duration threadEnd(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.machines(THREAD_END);
    }

    @Override
    public synchronized void close(final String task) {
        final Served served = open.remove(task);
        if (served == null) {
            return;
        }
        // Before the socket goes: a call its connections send from now on dispatches nothing.
        served.server().retire();
        try {
            served.server().close();
        } finally {
            served.sweep().close();
        }
        try {
            served.thread().join(threadEnd(context.limits()));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public synchronized void close() {
        for (final String task : List.copyOf(open.keySet())) {
            close(task);
        }
    }

    /**
     * Returns the parts a task's start recorded, read now: from its state, else from its durable
     * record.
     *
     * @param task The task's container.
     * @return Them, or {@code null} when it recorded none or they do not read: no right at all.
     */
    private @Nullable TaskParts partsOf(final String task) {
        return EndpointRights.recorded(context, task);
    }

    /**
     * Tells whether a task's endpoint carries a method as far as its recorded rights go: a writing
     * method only where its start recorded the right, every other one always.
     *
     * @param caller The task, as its socket establishes it.
     * @param method The method, without the interface.
     * @return Whether its rights allow it.
     */
    boolean carries(final Caller.Task caller, final String method) {
        return TaskMethodRights.carries(() -> partsOf(caller.task()), method);
    }

    /**
     * Tells whether a task's socket carries a call: {@code Info} always, every other one where the
     * file's section, the project's bound, and the task's recorded rights both do.
     */
    private boolean offers(
            final Caller.Task caller,
            final McpEndpoint endpoint,
            final ContractOperation operation) {
        final String call = operation.call();
        return Operation.INFO.call().equals(call)
                || policy.allows(endpoint, call) && carries(caller, call);
    }

    /**
     * Who calls on one task's socket, asked for every call: the socket's task, while the socket is
     * the one open for it and the container it answers for is the one the task's records name, and
     * no one otherwise. A connection of another account is no one either.
     *
     * <p>No one is answered nothing: the server closes the connection. So a connection made to a
     * socket that was closed since, or to the socket of a task whose name a new task took, reaches
     * no method, whatever it was connected to.
     */
    static final class TaskCallers implements CallerSource {

        private final PeerReader peers;
        private final Caller.Task caller;
        private final java.util.function.Supplier<@Nullable String> recorded;

        /** Whether the task is still reserved or found, asked while no container is recorded. */
        private final java.util.function.BooleanSupplier claimed;

        /** The container the socket answers for, once the task's records name one. */
        private final java.util.concurrent.atomic.AtomicReference<@Nullable String> container;

        private volatile boolean retired;

        /**
         * Constructor.
         *
         * @param peers Reads a connection's kernel credentials.
         * @param caller The socket's task.
         * @param recorded Reads the id the task's records name for its container now, {@code null}
         *     when they name none.
         * @param claimed Tells whether the task is still reserved or found, while none is recorded.
         * @param container The container's id recorded when the socket was opened, or {@code null}
         *     when the task was not made yet: then the first one recorded.
         */
        TaskCallers(
                final PeerReader peers,
                final Caller.Task caller,
                final java.util.function.Supplier<@Nullable String> recorded,
                final java.util.function.BooleanSupplier claimed,
                final @Nullable String container) {
            this.peers = peers;
            this.caller = caller;
            this.recorded = recorded;
            this.claimed = claimed;
            this.container = new java.util.concurrent.atomic.AtomicReference<>(container);
        }

        /**
         * Returns the socket's task.
         *
         * @return It.
         */
        Caller.Task caller() {
            return caller;
        }

        /**
         * Takes a task opened again when it is this socket's: of the same project, and with the
         * container the socket answers for, which a task made since it was opened becomes.
         *
         * @param project The project the task is opened for.
         * @param id The container's recorded id, or {@code null} when the task was not made yet.
         * @return Whether it is this socket's task.
         */
        boolean takes(final String project, final @Nullable String id) {
            if (!caller.project().equals(project)) {
                return false;
            }
            if (id == null) {
                return container.get() == null;
            }
            final String bound = container.compareAndExchange(null, id);
            return bound == null || bound.equals(id);
        }

        /** Answers no one from now on. */
        void retire() {
            retired = true;
        }

        @Override
        public Caller of(final SocketChannel channel, final @Nullable Map<String, Object> call)
                throws IOException {
            if (retired) {
                return new Caller.Unknown("the socket of " + caller.task() + " was closed");
            }
            if (!peers.read(channel).sameUser()) {
                return new Caller.Unknown("The connection is not of the server's own user");
            }
            final String now = recorded.get();
            final String bound =
                    now == null ? container.get() : container.compareAndExchange(null, now);
            if (bound != null && !bound.equals(now)) {
                return new Caller.Unknown(
                        "the container " + caller.task() + " this socket answered for is gone");
            }
            if (bound == null && now == null && !claimed.getAsBoolean()) {
                // Not made yet, and its start gave the name up: no task is behind the socket.
                return new Caller.Unknown("no task " + caller.task() + " is reserved or found");
            }
            return caller;
        }

        @Override
        public boolean readsTheCall() {
            return true;
        }
    }

    /**
     * One task's socket: every contract the daemon serves, cut to the calls its file and the task's
     * recorded rights carry, each held to the task by {@link TaskGuard}.
     */
    private final class TaskSocket {

        /** Who every call on this socket comes from. */
        private final TaskCallers callers;

        /** What the file allowed at the socket's last open; each call reads it once. */
        private volatile McpEndpoint endpoint;

        private final HttpServer server;

        TaskSocket(
                final TaskCallers callers,
                final McpEndpoint endpoint,
                final Path socket,
                final ReadingSweep sweep)
                throws IOException {
            this.callers = callers;
            this.endpoint = endpoint;
            final DaemonContracts contracts =
                    new DaemonContracts(
                            new TaskGuard(
                                    callers.caller(),
                                    this::endpoint,
                                    McpTaskSockets.this::offers,
                                    rules,
                                    own,
                                    cuts),
                            functions);
            PoreloDaemon.register(
                    contracts, context, inventory, control, signIns, sweep, reviews, null);
            this.server =
                    HttpServer.bind(
                            new HttpServer.Settings(
                                    socket,
                                    TracedRoutes.ofTask(
                                            contracts.routes(), callers.caller().task()),
                                    callers,
                                    SocketContext::openUnixSocket,
                                    () -> DaemonDocument.of(contracts.routes(), callers.caller()),
                                    Limits.LARGEST_ANSWER,
                                    Limits.LARGEST_ANSWER,
                                    ProgramLog.lines(
                                            "porelod: ",
                                            "the server of a task's socket wrote a line")));
        }

        /** Serves the socket on a thread of its own. */
        Thread start() {
            return Thread.ofPlatform()
                    .daemon()
                    .name("porelod-mcp-" + callers.caller().task())
                    .start(server);
        }

        /**
         * Takes a task opened again when it is this socket's.
         *
         * @param project The project the task is opened for.
         * @param id The container's recorded id, or {@code null} when the task was not made yet.
         * @return Whether it is this socket's task.
         */
        boolean takes(final String project, final @Nullable String id) {
            return callers.takes(project, id);
        }

        /** Answers no one from now on, on connections made before too. */
        void retire() {
            callers.retire();
        }

        private McpEndpoint endpoint() {
            return endpoint;
        }

        /**
         * Takes what the file allows now, for the next call and the next description. A call
         * already running keeps the endpoint it read.
         *
         * @param now The file's section as it reads now.
         */
        void allow(final McpEndpoint now) {
            endpoint = now;
        }

        void close() {
            server.close();
        }
    }
}
