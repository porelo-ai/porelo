package org.fuin.porelo.daemon;

import static org.fuin.porelo.app.task.TaskMethodRights.SIGN_FOR;
import static org.fuin.porelo.daemon.IdlCutter.cut;
import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.ReplyFilters.ofCommit;
import static org.fuin.porelo.daemon.ReplyFilters.ofItsTasks;
import static org.fuin.porelo.daemon.ReplyFilters.onlyAt;
import static org.fuin.porelo.daemon.ReplyFilters.ownProject;
import static org.fuin.porelo.daemon.ReplyFilters.ownProjectRows;
import static org.fuin.porelo.daemon.ReplyFilters.ownPrompts;
import static org.fuin.porelo.daemon.ReplyFilters.ownRows;
import static org.fuin.porelo.daemon.ReplyFilters.withoutTheRun;
import static org.fuin.porelo.daemon.TaskRefusals.noSuchPush;
import static org.fuin.porelo.daemon.TaskRightsPolicy.AT_ITS_PLACE;
import static org.fuin.porelo.daemon.TaskRightsPolicy.HELD;
import static org.fuin.porelo.daemon.TaskRightsPolicy.PROJECT_LISTS;
import static org.fuin.porelo.daemon.TaskRightsPolicy.PROJECT_ROWS;
import static org.fuin.porelo.daemon.TaskRightsPolicy.TASK_LISTS;
import static org.fuin.porelo.daemon.TaskRightsPolicy.TASK_ROWS;
import static org.fuin.porelo.daemon.TaskRightsPolicy.readsTheRun;
import static org.fuin.porelo.daemon.TaskRightsPolicy.takingAProject;
import static org.fuin.porelo.daemon.TaskRightsPolicy.takingATask;

import java.io.IOException;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.ReviewRequest;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.EndpointRights;
import org.fuin.porelo.app.task.LaunchRequest;
import org.fuin.porelo.app.task.McpDaemonSockets;
import org.fuin.porelo.app.task.SignForRequest;
import org.fuin.porelo.app.task.StartRequest;
import org.fuin.porelo.app.task.TaskCallRefusal;
import org.fuin.porelo.app.task.TaskCallRules;
import org.fuin.porelo.app.task.TaskCallScope;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.task.TaskMethodRights;
import org.fuin.porelo.app.task.TaskPushPlace;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.project.McpEndpoint;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.Caller;
import org.fuin.porelo.wire.varlink.CallerSource;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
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
 * mcp.methods} names at the task's last start or resume and no other, so a method not named answers
 * {@code MethodNotFound}; each open reads the file again and the served socket takes it; its
 * interface description is Tasks1 with every other method dropped, every type and error kept. The
 * section is the project's bound: within it, {@code Start}, {@code Stop}, {@code Done} and {@code
 * Report} are carried only where the task's recorded rights hold {@code start}, {@code stop},
 * {@code done} and {@code report}, read at each call; a task whose record does not read holds none.
 * A {@code Start} on it is held to the file's limits, gives the started task at most the caller's
 * own workspace, equipment and rights, and records the caller as its parent; a {@code Stop} on it
 * takes only the caller's own, and any other call naming a task only the caller or its own. {@code
 * Pending}, {@code Review} and {@code ReviewPage} answer only for the gate push that is the
 * caller's recorded place.
 */
final class McpTaskSockets implements McpDaemonSockets.Opener, AutoCloseable {

    /** The directory under Porelo's runtime directory the sockets lie in. */
    static final String DIRECTORY = "mcp";

    /** What a task's socket is called in it, after the task. */
    static final String SUFFIX = ".daemon.sock";

    /** What the file allowed when a call came in, read once and kept for the call's length. */
    private static final ScopedValue<McpEndpoint> ALLOWED = ScopedValue.newInstance();

    /** What a task is called: a container name, which becomes a file name here. */
    private static final java.util.regex.Pattern TASK =
            java.util.regex.Pattern.compile(ContainerName.NAME_PATTERN);

    /** The longest name taken, so its socket's file name fits. */
    private static final int TASK_LENGTH = 208;

    private final PoreloContext context;
    private final TaskInventory inventory;
    private final TaskControl control;
    private final Map<String, Served> open = new ConcurrentHashMap<>();

    /** Decides each start over the tasks' sockets and holds the starts running now. */
    private final org.fuin.porelo.app.task.ChildStartAdmission admission;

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
        this.policy = policy;
        this.reviews = reviews;
        this.signIns = signIns;
        this.context = context;
        this.inventory = TaskInventory.deriving(context);
        final org.fuin.porelo.app.task.ChildStartRecords records =
                new org.fuin.porelo.app.task.ChildStartRecords(context, inventory);
        this.admission = new org.fuin.porelo.app.task.ChildStartAdmission(records);
        this.rules = new TaskCallRules(records);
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
                            org.fuin.porelo.app.model.ProjectSource.require(context, project));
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
        final TaskSocket server;
        try {
            server =
                    new TaskSocket(
                            socket,
                            new TaskCallers(
                                    org.fuin.porelo.core.process.SocketPeer::read,
                                    new Caller.Task(project, task),
                                    () -> recordedId(task),
                                    () -> claimed(task, project),
                                    id),
                            endpoint,
                            takingATask());
        } catch (VarlinkException ex) {
            throw new IOException(ex.getMessage(), ex);
        }
        final Thread thread;
        final ReadingSweep sweep = new ReadingSweep(context.limits().polling(ReadingSweep.EVERY));
        // Whatever ends this early, an Error too, leaves no sweep on the shared timer.
        boolean opened = false;
        try {
            try {
                server.reporting(org.fuin.porelo.app.cli.PoreloVersion.version());
                PoreloDaemon.register(
                        server, context, inventory, control, signIns, sweep, reviews, null);
                // Registered on a task's own socket alone, for its task alone, and answered only
                // while its file allows.
                TypedMethods.register(
                        server,
                        TaskRequests.SIGN_FOR,
                        Allowed.TASK,
                        (caller, request, replies) ->
                                replies.last(
                                        signFor(
                                                context,
                                                asTask(caller, SIGN_FOR),
                                                ALLOWED.get(),
                                                request)));
                // Once every method is registered: its description names only what it may call.
                server.allow(endpoint);
                thread = Thread.ofPlatform().daemon().name("porelod-mcp-" + task).start(server);
            } catch (RuntimeException ex) {
                // Bound and not served: the socket goes, as a stale one would.
                server.close();
                throw new IOException("the socket of " + task + " cannot be served", ex);
            }
            open.put(task, new Served(server, thread, sweep));
            opened = true;
        } finally {
            if (!opened) {
                sweep.close();
            }
        }
        return Optional.of(socket);
    }

    /**
     * Returns the server of a task's open socket, for a test that registers on it as {@link
     * PoreloDaemon#register} does.
     *
     * @param task The task.
     * @return Its server, or {@code null} when it has no open socket.
     */
    synchronized @Nullable VarlinkServer served(final String task) {
        final Served served = open.get(task);
        return served == null ? null : served.server();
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
     * Runs a start the task's admission allows while it holds its place among the caller's
     * children, and otherwise answers the admission's refusal.
     */
    void start(
            final Caller.Task task,
            final McpEndpoint endpoint,
            final Map<String, Object> parameters,
            final VarlinkServer.Replies replies,
            final TypedMethods.Handler<StartRequest> start)
            throws IOException {
        start(
                task,
                endpoint,
                parameters.keySet(),
                () -> TypedMethods.read(TaskRequests.START, parameters),
                replies,
                start);
    }

    /**
     * Runs a start over a task's socket on the call read once: the method is handed the request the
     * admission settled, never one read again.
     */
    private void start(
            final Caller.Task task,
            final McpEndpoint endpoint,
            final Run<?> call,
            final VarlinkServer.Replies replies)
            throws IOException {
        start(
                task,
                endpoint,
                call.sent(),
                () -> call.read(TaskRequests.START),
                replies,
                (caller, request, through) ->
                        call.runSettled(TaskRequests.START, request, through));
    }

    private void start(
            final Caller.Task task,
            final McpEndpoint endpoint,
            final java.util.Set<String> sent,
            final java.util.function.Supplier<StartRequest> read,
            final VarlinkServer.Replies replies,
            final TypedMethods.Handler<StartRequest> start)
            throws IOException {
        final String project = task.project();
        // A caller that is no task of the project, and a parameter no task may set, are refused
        // before the call is read; a malformed field before any other refusal of the admission.
        final org.fuin.porelo.app.task.ChildStartAdmission.Refused screened =
                admission.screened(task, sent);
        if (screened != null) {
            throw TaskRefusals.of(screened.refusal());
        }
        final StartRequest asked = read.get();
        final org.fuin.porelo.app.task.ChildStartAdmission.Answer answer;
        try {
            answer =
                    admission.admit(
                            task,
                            sent,
                            asked,
                            endpoint,
                            new org.fuin.porelo.app.task.ChildStartAdmission.Launch() {
                                @Override
                                public StartParts taken(final StartRequest asked) {
                                    return childParts(project, asked);
                                }

                                @Override
                                public org.fuin.porelo.app.task.ChildStartAdmission.Naming naming(
                                        final StartRequest asked) {
                                    final org.fuin.porelo.app.task.TaskNames.@Nullable Chosen
                                            first =
                                                    asked.named().isEmpty()
                                                            ? TaskRequestMapper.unnamed(
                                                                    asked, context)
                                                            : null;
                                    final LaunchRequest request =
                                            TaskRequestMapper.request(asked, context, first, task);
                                    return new org.fuin.porelo.app.task.ChildStartAdmission.Naming(
                                            request.task(), request.shortName(), first);
                                }
                            });
        } catch (final BadRequest bad) {
            // Judged where the start judged it before it read records.
            throw TypedMethods.invalid(bad);
        }
        final org.fuin.porelo.app.task.ChildStartAdmission.Admitted admitted =
                switch (answer) {
                    case org.fuin.porelo.app.task.ChildStartAdmission.Refused refused ->
                            throw TaskRefusals.of(refused.refusal());
                    case org.fuin.porelo.app.task.ChildStartAdmission.Admitted allowed -> allowed;
                };
        final org.fuin.porelo.app.task.ChildStartAdmission.Reservation place =
                admitted.reservation();
        try {
            // Credential preflight and its wait belong inside the reservation, before launch
            // effects.
            // The run's lines and answer are what Logs and Tail read: a section that allows neither
            // gets neither through Start.
            start.call(
                    task,
                    admitted.request(),
                    released(place, readsTheRun(endpoint) ? replies : withoutTheRun(replies)));
        } finally {
            place.release();
        }
    }

    /**
     * Signs a request to a service as a task: the task is its socket's, never a parameter, and its
     * key and certificate are read from the vault at this call and dropped after it.
     *
     * @param context The machine.
     * @param task The task its socket established for the call.
     * @param endpoint What the project's file allows now, whose {@code signed} lists the services.
     * @param request The call's {@code service} and {@code bytes}.
     * @return The reply: the armored signature and the principal it names.
     */
    private static Map<String, Object> signFor(
            final PoreloContext context,
            final Caller.Task task,
            final McpEndpoint endpoint,
            final SignForRequest request) {
        final String container = task.task();
        final String project = task.project();
        final String service = request.service();
        if (!McpEndpoint.SERVICE.matcher(service).matches()) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "service"));
        }
        if (!endpoint.signsFor(service)) {
            throw new VarlinkException(INTERFACE + ".ServiceNotSigned", Map.of("service", service));
        }
        final byte[] bytes;
        try {
            bytes = java.util.Base64.getDecoder().decode(request.bytes());
        } catch (IllegalArgumentException notBase64) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "bytes"));
        }
        if (!(new org.fuin.porelo.app.taskstate.TaskIdentities(context).lookup(container, project)
                instanceof org.fuin.porelo.app.taskstate.TaskIdentities.Found found)) {
            throw new VarlinkException(
                    INTERFACE + ".TaskUncertified",
                    Map.of("reason", "the identity of " + container + " cannot be read"));
        }
        final org.fuin.porelo.app.kernel.TaskIdentity identity = found.identity();
        final org.fuin.porelo.app.model.TaskSecrets secrets =
                new org.fuin.porelo.app.model.TaskSecrets(context);
        try {
            final org.fuin.porelo.app.task.ServiceSigner.Signed signed =
                    org.fuin.porelo.app.task.ServiceSigner.sign(
                            service,
                            project,
                            identity.task(),
                            bytes,
                            () -> secrets.signing(identity),
                            java.time.Instant.now());
            return Map.of("signature", signed.signature(), "principal", signed.principal());
        } catch (org.fuin.porelo.app.task.ServiceSigner.Refused refused) {
            throw switch (refused.why()) {
                case NOT_A_REQUEST ->
                        new VarlinkException(
                                "org.varlink.service.InvalidParameter",
                                Map.of("parameter", "bytes"));
                case UNCERTIFIED ->
                        new VarlinkException(
                                INTERFACE + ".TaskUncertified",
                                Map.of(
                                        "reason",
                                        java.util.Objects.requireNonNull(refused.getMessage())));
                case ENDED ->
                        new VarlinkException(
                                INTERFACE + ".CertificateEnded",
                                Map.of(
                                        "principal",
                                        org.fuin.porelo.app.task.ServiceSigner.principal(
                                                project, identity.task()),
                                        "ended",
                                        refused.ended().map(String::valueOf).orElse("")));
            };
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

    /** A method the endpoint does not carry, answered as one it does not have. */
    private static VarlinkException notCarried(final String method) {
        return new VarlinkException(
                "org.varlink.service.MethodNotFound", Map.of("method", INTERFACE + "." + method));
    }

    /**
     * Returns the task a call on a task's socket comes from. Its source names no other caller; one
     * that is no task is answered as at a method the socket does not carry, and nothing runs.
     *
     * @param caller The caller the socket established for the call.
     * @param method The method called, without the interface.
     * @return It, as a task.
     */
    private static Caller.Task asTask(final Caller caller, final String method) {
        if (caller instanceof Caller.Task task) {
            return task;
        }
        throw notCarried(method);
    }

    /**
     * Returns the parts a start over a task's socket gives the started task, every member it leaves
     * out resolved to its default, as the daemon's own Start takes them: what it names, checked
     * against Porelo's own start rules. Nothing of another task is looked up for it.
     *
     * @param project The caller's project, whose file the start is read against.
     * @param parameters What the start carries.
     * @return What it names and the parts that follow.
     * @throws VarlinkException {@code InvalidParameter} for a member of the wrong shape, {@code
     *     StartRuleBroken} for parts that break one of Porelo's own rules.
     */
    private StartParts childParts(final String project, final StartRequest asked) {
        final String repository = asked.repositoryNamed();
        return RunPlaces.taken(
                context,
                asked,
                org.fuin.porelo.app.model.ProjectSource.require(context, project),
                asked.named(),
                repository.isEmpty() ? null : repository);
    }

    /**
     * Holds {@code Pending}, {@code Review} and {@code ReviewPage} to the gate push that is the
     * caller's recorded place, as {@link TaskPushPlace} decides: {@code Pending} shows that push's
     * row alone, the other two answer only for that push, at the commit it waits with, and {@code
     * Review} is handed the base the rule checked, by its commit, never the name again.
     *
     * @param caller The task its socket established for the call, handed on to the method.
     * @param name The method called.
     * @param scope What the call names.
     * @param call The call, read once when it is run.
     * @param replies Where its answer goes.
     * @throws IOException When the answer cannot be sent.
     */
    private void atItsPlace(
            final Caller.Task caller,
            final String name,
            final TaskCallScope scope,
            final Run<?> call,
            final VarlinkServer.Replies replies)
            throws IOException {
        // Read before the gate is: a repository or an upstream of another type reads as none in
        // the scope, which names the caller's own place.
        call.readable();
        final RunPlace place =
                TaskPushPlace.place(
                        caller, RunPlace.recordedPlace(context, caller.task()), scope.repository());
        if ("Pending".equals(name)) {
            call.run(onlyAt(place, replies));
            return;
        }
        final GateOpener opener =
                new GateOpener(
                        new org.fuin.porelo.app.gate.GateAddress(
                                scope.project(), scope.upstream(), scope.repository()));
        final TaskPushPlace.AtPush at =
                switch (TaskPushPlace.admit(name, place, scope, opener)) {
                    case TaskPushPlace.Refused refused -> throw TaskRefusals.of(refused.refusal());
                    case TaskPushPlace.AtPush admitted -> admitted;
                };
        final GitGate gate = opener.opened();
        try {
            if ("Review".equals(name)) {
                // Review is handed its request as read, its base the commit checked, never the
                // name again: a ref moved since would read past it.
                final ReviewRequest review = call.read(GateRequests.REVIEW);
                call.runSettled(
                        GateRequests.REVIEW,
                        at.base() == null ? review : review.withAgainst(at.base()),
                        ofCommit(at.head(), replies));
            } else {
                call.run(ofCommit(at.head(), replies));
            }
        } catch (GateException ex) {
            if (gate.waiting(at.name()) == null) {
                throw noSuchPush();
            }
            throw ex;
        }
    }

    /**
     * Opens the caller's gate when the place's rule first asks it, not before: a call naming
     * another push is refused before the project's file or the upstream is read.
     */
    private final class GateOpener implements java.util.function.Supplier<TaskPushPlace.Gate> {

        private final org.fuin.porelo.app.gate.GateAddress address;
        private @Nullable GitGate gate;

        GateOpener(final org.fuin.porelo.app.gate.GateAddress address) {
            this.address = address;
        }

        @Override
        public TaskPushPlace.Gate get() {
            final GitGate opened = PoreloDaemon.gate(address, context);
            gate = opened;
            return pushesOf(opened);
        }

        /** The gate the rule asked, once it admitted the call. */
        GitGate opened() {
            return java.util.Objects.requireNonNull(gate, "the rule admits no push unasked");
        }
    }

    /** The caller's gate, as the place's rule asks it. */
    private static TaskPushPlace.Gate pushesOf(final GitGate gate) {
        return new TaskPushPlace.Gate() {
            @Override
            public @Nullable String waiting(final String name) {
                final GitGate.Waiting waiting = gate.waiting(name);
                return waiting == null ? null : waiting.commit();
            }

            @Override
            public String namedBase(final String against) {
                return gate.namedBase(against);
            }

            @Override
            public boolean contains(final String head, final String base) {
                return gate.contains(head, base);
            }
        };
    }

    /**
     * One call on a task's socket that its rule admitted: read once, when first needed, and run on
     * what was read or on a request the rule settled from it. A method whose answers name other
     * tasks of the project is answered through the reader's cut.
     *
     * @param <R> The method's request record.
     */
    private final class Run<R extends Record> {

        private final Caller.Task caller;
        private final String name;
        private final TypedMethods.Registered<R> method;
        private final Map<String, Object> parameters;
        private TypedMethods.@Nullable Decoded<R> decoded;

        Run(
                final Caller.Task caller,
                final String name,
                final TypedMethods.Registered<R> method,
                final Map<String, Object> parameters) {
            this.caller = caller;
            this.name = name;
            this.method = method;
            this.parameters = parameters;
        }

        /** The call as read, read at the first need of it. */
        private TypedMethods.Decoded<R> decoded() {
            TypedMethods.Decoded<R> read = decoded;
            if (read == null) {
                read = method.decode(parameters);
                decoded = read;
            }
            return read;
        }

        /**
         * Returns the names of the fields the call carried.
         *
         * @return They.
         */
        java.util.Set<String> sent() {
            return decoded().sent();
        }

        /**
         * Returns the call's request as the method's record reads it.
         *
         * @param <T> The record.
         * @param type The method and its record, this run's.
         * @return It.
         * @throws VarlinkException {@code InvalidParameter} naming a field the record refused.
         */
        <T extends Record> T read(final TypedMethods.RequestType<T> type) {
            return type.type().cast(decoded().read());
        }

        /**
         * Refuses the call when the method's record cannot read it.
         *
         * @throws VarlinkException {@code InvalidParameter} naming the field the record refused.
         */
        void readable() {
            decoded().read();
        }

        /**
         * Runs the method on the call as read.
         *
         * @param replies Where its answer goes.
         * @throws IOException When it cannot be sent.
         */
        void run(final VarlinkServer.Replies replies) throws IOException {
            method.handle(caller, decoded(), cut(replies));
        }

        /**
         * Runs the method on a request settled from the call, never read from it again.
         *
         * @param <T> The record.
         * @param type The method and its record, this run's.
         * @param settled The request.
         * @param replies Where its answer goes.
         * @throws IOException When it cannot be sent.
         */
        <T extends Record> void runSettled(
                final TypedMethods.RequestType<T> type,
                final T settled,
                final VarlinkServer.Replies replies)
                throws IOException {
            TypedMethods.handler(method, type).call(caller, settled, cut(replies));
        }

        private VarlinkServer.Replies cut(final VarlinkServer.Replies replies) {
            // A task that reads another's work is answered what concerns itself and its place;
            // cut before the project's own cut, so a change of another task changes no answer.
            final VarlinkServer.Replies shown = SourceAddresses.hidden(replies);
            return ReaderCuts.METHODS.contains(name)
                    ? ReaderCuts.of(context, caller, name, shown)
                    : shown;
        }
    }

    /**
     * Returns replies whose last one first ends the start's reservation: a caller told the start
     * ended may start the task again at once, before the start's thread has returned.
     *
     * @param place The start's place among those starting.
     * @param replies Where the replies go.
     * @return The replies to answer through.
     */
    private static VarlinkServer.Replies released(
            final org.fuin.porelo.app.task.ChildStartAdmission.Reservation place,
            final VarlinkServer.Replies replies) {
        return new VarlinkServer.Replies() {
            @Override
            public void more(final Map<String, Object> parameters) throws IOException {
                replies.more(parameters);
            }

            @Override
            public void last(final Map<String, Object> parameters) throws IOException {
                place.release();
                replies.last(parameters);
            }

            @Override
            public boolean streaming() {
                return replies.streaming();
            }

            @Override
            public boolean open() {
                return replies.open();
            }
        };
    }

    /**
     * Refuses a call naming a task that is not the caller's own, as {@link TaskCallRules#own}
     * decides.
     *
     * @param from The caller, as its socket established it for the call.
     * @param parameters The call's parameters; a {@code task} left out names none.
     * @param itself Whether the caller may name itself.
     */
    void own(final Caller.Task from, final Map<String, Object> parameters, final boolean itself) {
        refuse(rules.own(from, TaskCallScope.from(parameters).task(), itself));
    }

    /** Answers a rule's refusal, when it refused. */
    private static void refuse(final @Nullable TaskCallRefusal refusal) {
        if (refusal != null) {
            throw TaskRefusals.of(refusal);
        }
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

        private final VarlinkServer.PeerReader peers;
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
                final VarlinkServer.PeerReader peers,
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
     * One task's socket: a server that keeps only the methods its file allows, each handed the task
     * the socket established for its call, with a start held to the file, and a stop or any other
     * call naming a task held to the task's own.
     *
     * <p>The guards read the caller each call is handed, never a value the socket kept.
     *
     * <p>A method registered for callers that are no task is answered as one the file does not
     * name, before the file or the task's rights are asked, and never runs.
     */
    private final class TaskSocket extends VarlinkServer {

        /** Who every call on this socket comes from. */
        private final TaskCallers callers;

        /** What the file allowed at the socket's last open; each call reads it once, as ALLOWED. */
        private volatile McpEndpoint endpoint;

        private final Set<String> takingATask;
        private final Set<String> takingAProject = takingAProject();

        TaskSocket(
                final Path socket,
                final TaskCallers callers,
                final McpEndpoint endpoint,
                final Set<String> takingATask) {
            super(socket, INTERFACE, callers);
            this.callers = callers;
            this.endpoint = endpoint;
            this.takingATask = Set.copyOf(takingATask);
            // A method its task may not call is answered as a name nobody registered: the same
            // answer, the connection kept.
            refusingAsNotFound();
        }

        /**
         * Returns the socket's task.
         *
         * @return It.
         */
        Caller.Task caller() {
            return callers.caller();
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

        /**
         * Returns what the file allows now.
         *
         * @return The endpoint this socket answers by.
         */
        McpEndpoint endpoint() {
            return endpoint;
        }

        /**
         * Takes what the file allows now: the methods answered, the description, and what a start
         * is held to. A call already running keeps the endpoint it read.
         *
         * @param now The file's section as it reads now.
         */
        void allow(final McpEndpoint now) {
            endpoint = now;
            // Cut by the task's recorded rights as each call is held to them: a start records them
            // before its socket is opened, and they stay for the task's life.
            final Set<String> kept = new HashSet<>();
            for (final String method : now.methods()) {
                if (carries(caller(), method)) {
                    kept.add(method);
                }
            }
            if (!now.signed().isEmpty()) {
                kept.add(SIGN_FOR);
            }
            // Nor a method registered for callers its task is not, which it is answered as not
            // found, whatever the file names.
            kept.removeIf(
                    method ->
                            !allowedOf(INTERFACE + "." + method)
                                    .map(allowed -> allowed.admits(caller()))
                                    .orElse(false));
            describedBy(cut(PoreloDaemon.description(), kept));
        }

        @Override
        public VarlinkServer method(
                final String name, final Allowed allowed, final VarlinkServer.Method method) {
            return super.method(name, allowed, guarded(name, allowed, method));
        }

        @Override
        public VarlinkServer method(
                final String iface,
                final String name,
                final Allowed allowed,
                final VarlinkServer.Method method) {
            return super.method(iface, name, allowed, guarded(name, allowed, method));
        }

        @Override
        public VarlinkServer methodEndingWithItsCaller(
                final String name, final Allowed allowed, final VarlinkServer.Method method) {
            return super.methodEndingWithItsCaller(name, allowed, guarded(name, allowed, method));
        }

        @Override
        public VarlinkServer methodEndingWithItsCaller(
                final String iface,
                final String name,
                final Allowed allowed,
                final VarlinkServer.Method method) {
            return super.methodEndingWithItsCaller(
                    iface, name, allowed, guarded(name, allowed, method));
        }

        /** One call as a guard below runs it: told the task it comes from and what it names. */
        @FunctionalInterface
        private interface TaskCall {
            void call(
                    Caller.Task caller,
                    TaskCallScope scope,
                    Run<?> call,
                    VarlinkServer.Replies replies)
                    throws IOException;
        }

        /**
         * Wraps a method in the file's check first, then in the rule that holds it to the caller;
         * the rule decides on the call's scope, and the method runs on the call read once, or on a
         * request the rule settled from it. A method a task can call must be registered as its
         * record, or it is not registered at all. That every record a task can call that names a
         * task or a project is held to the caller's own is proven over the registrations by a test,
         * not here: reading a record's components at run time needs reflection a native image does
         * not carry.
         *
         * @throws IllegalStateException For a method a task can call that no rule could hold.
         */
        private VarlinkServer.Method guarded(
                final String name, final Allowed allowed, final VarlinkServer.Method registered) {
            // One that names no callers is refused by the server itself.
            final boolean forATask = allowed != null && allowed.admits(caller());
            if (!(registered instanceof TypedMethods.Registered<?> typed)) {
                if (forATask) {
                    throw new IllegalStateException(
                            name + " answers a task but does not read its call as a record");
                }
                // Answered to a task as a method it does not have, before this runs.
                return registered;
            }
            final TaskCall held = holding(name);
            return (caller, parameters, replies) -> {
                // The task this call comes from, as the socket established it for this call; a
                // call already running keeps the one it was handed.
                final Caller.Task task = asTask(caller, name);
                final McpEndpoint allowedNow = endpoint;
                // The file's section is the project's bound; the task's recorded rights, read at
                // each call, decide within it.
                if (!policy.allows(allowedNow, name) || !carries(task, name)) {
                    throw notCarried(name);
                }
                final TaskCallScope scope = TaskCallScope.from(parameters);
                final Run<?> call = runOf(task, name, typed, parameters);
                ScopedValue.where(ALLOWED, allowedNow)
                        .call(
                                () -> {
                                    held.call(task, scope, call, replies);
                                    return null;
                                });
            };
        }

        private <R extends Record> Run<R> runOf(
                final Caller.Task task,
                final String name,
                final TypedMethods.Registered<R> typed,
                final Map<String, Object> parameters) {
            return new Run<>(task, name, typed, parameters);
        }

        /** The rule a method is held to on this socket, by what the contract says it names. */
        private TaskCall holding(final String name) {
            if (TaskRequests.START.method().equals(name)) {
                return (caller, scope, call, replies) ->
                        start(caller, ALLOWED.get(), call, replies);
            }
            if ("Stop".equals(name) || takingATask.contains(name)) {
                // A stop takes its children alone; any other call naming a task, the caller too.
                final boolean itself = !"Stop".equals(name);
                // A method naming a task and a project, as Peers does, is held by both.
                final boolean alsoProject = takingAProject.contains(name);
                return (caller, scope, call, replies) -> {
                    refuse(rules.own(caller, scope.task(), itself));
                    if (alsoProject) {
                        refuse(TaskCallRules.ownProject(caller, scope.project()));
                    }
                    call.run(replies);
                };
            }
            if (AT_ITS_PLACE.contains(name)) {
                return (caller, scope, call, replies) -> {
                    refuse(TaskCallRules.ownProject(caller, scope.project()));
                    atItsPlace(caller, name, scope, call, replies);
                };
            }
            if (takingAProject.contains(name)) {
                return (caller, scope, call, replies) -> {
                    refuse(TaskCallRules.ownProject(caller, scope.project()));
                    call.run(replies);
                };
            }
            if ("Prompts".equals(name)) {
                // Every task's questions come through the daemon's stream; a task's agent reads
                // its own project's, as it lists only them.
                return (caller, scope, call, replies) ->
                        call.run(ownPrompts(context, caller.project(), replies));
            }
            if (HELD.contains(name)) {
                return (caller, scope, call, replies) -> {
                    throw TaskRefusals.of(TaskCallRules.heldWhole(caller));
                };
            }
            if ("Ecosystems".equals(name)) {
                return (caller, scope, call, replies) -> {
                    if (!scope.checkout().isEmpty()) {
                        throw TaskRefusals.of(TaskCallRules.heldWhole(caller));
                    }
                    call.run(replies);
                };
            }
            if (PROJECT_ROWS.contains(name)) {
                return (caller, scope, call, replies) ->
                        call.run(
                                ownRows(
                                        row -> caller.project().equals(row.get("project")),
                                        replies));
            }
            if (TASK_ROWS.contains(name)) {
                return (caller, scope, call, replies) ->
                        call.run(ownRows(ofItsTasks(context, caller.project()), replies));
            }
            if (PROJECT_LISTS.contains(name)) {
                // A task's agent reads its own project's row, not the person's every project.
                return (caller, scope, call, replies) ->
                        call.run(ownProjectRows(caller.project(), replies));
            }
            if (TASK_LISTS.contains(name)) {
                // The person's every task is theirs to read; a task's agent reads its own
                // project's.
                return (caller, scope, call, replies) ->
                        call.run(
                                ownProject(
                                        context,
                                        caller.project(),
                                        readsTheRun(ALLOWED.get()),
                                        replies));
            }
            return (caller, scope, call, replies) -> call.run(replies);
        }
    }

    /**
     * Checks a draft as {@code CheckProjectFile} answers it, adding what only the daemon can say
     * about its {@code mcp} section to what Porelo refuses anywhere.
     *
     * @param checked What the machine's check answered.
     * @param text The draft.
     * @return The answer, with any refused method.
     */
    static Map<String, Object> checked(final Map<String, Object> checked, final String text) {
        final List<String> refused = new ArrayList<>();
        if (checked.get("refused") instanceof List<?> already) {
            already.forEach(each -> refused.add(String.valueOf(each)));
        }
        try {
            ProjectReader.endpoint(new java.io.StringReader(text), "project.yml")
                    .ifPresent(
                            endpoint ->
                                    refused.addAll(TaskRightsPolicy.refusals(endpoint.methods())));
        } catch (ProjectException ex) {
            // Refused already, as the machine's check reads the same file.
        }
        final Map<String, Object> answer = new LinkedHashMap<>(checked);
        answer.put("refused", List.copyOf(refused));
        return answer;
    }
}
