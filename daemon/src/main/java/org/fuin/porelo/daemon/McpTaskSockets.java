package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.IdlCutter.cut;
import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.ReplyFilters.heldFromATask;
import static org.fuin.porelo.daemon.ReplyFilters.ofCommit;
import static org.fuin.porelo.daemon.ReplyFilters.ofItsTasks;
import static org.fuin.porelo.daemon.ReplyFilters.onlyAt;
import static org.fuin.porelo.daemon.ReplyFilters.ownProject;
import static org.fuin.porelo.daemon.ReplyFilters.ownProjectRows;
import static org.fuin.porelo.daemon.ReplyFilters.ownPrompts;
import static org.fuin.porelo.daemon.ReplyFilters.ownRows;
import static org.fuin.porelo.daemon.ReplyFilters.withoutTheRun;
import static org.fuin.porelo.daemon.TaskRightsPolicy.AT_ITS_PLACE;
import static org.fuin.porelo.daemon.TaskRightsPolicy.HELD;
import static org.fuin.porelo.daemon.TaskRightsPolicy.PROJECT_LISTS;
import static org.fuin.porelo.daemon.TaskRightsPolicy.PROJECT_ROWS;
import static org.fuin.porelo.daemon.TaskRightsPolicy.SIGN_FOR;
import static org.fuin.porelo.daemon.TaskRightsPolicy.START_PARAMETERS;
import static org.fuin.porelo.daemon.TaskRightsPolicy.TASK_LISTS;
import static org.fuin.porelo.daemon.TaskRightsPolicy.TASK_ROWS;
import static org.fuin.porelo.daemon.TaskRightsPolicy.WRITING;
import static org.fuin.porelo.daemon.TaskRightsPolicy.againstRefused;
import static org.fuin.porelo.daemon.TaskRightsPolicy.namesPoreloRef;
import static org.fuin.porelo.daemon.TaskRightsPolicy.noSuchPush;
import static org.fuin.porelo.daemon.TaskRightsPolicy.readsTheRun;
import static org.fuin.porelo.daemon.TaskRightsPolicy.refuseBeyond;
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
import org.fuin.porelo.app.base.McpDaemonSockets;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.TaskIdentities;
import org.fuin.porelo.app.base.TaskReservations;
import org.fuin.porelo.app.gate.ReviewRequest;
import org.fuin.porelo.app.model.EndpointRights;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.LaunchRequest;
import org.fuin.porelo.app.task.SignForRequest;
import org.fuin.porelo.app.task.StartRequest;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.core.project.McpEndpoint;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.ProjectReader;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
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

    /**
     * The starts running now over the tasks' sockets, one entry per call under a token of its own,
     * so two starts at once both count and one ending frees only its own place. Guarded by itself.
     */
    private final Map<Object, Starting> starting = new java.util.HashMap<>();

    /** One start running now: who asked for it, and the container it is making or bringing back. */
    private record Starting(String caller, String container) {}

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
                        return TaskRightsPolicy.fileAllows(endpoint, method);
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
                server.reporting(org.fuin.porelo.app.base.PoreloVersion.version());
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
     * Refuses a start the file's limits do not allow, and otherwise runs it while counting it as
     * one of the caller's: a prompt run unattended, in the caller's own project, with only the
     * parameters a task may set, and a task brought back only when it is the caller's and with the
     * agent and model it was made with.
     */
    void start(
            final Caller.Task task,
            final McpEndpoint endpoint,
            final Map<String, Object> parameters,
            final VarlinkServer.Replies replies,
            final TypedMethods.Handler<StartRequest> start)
            throws IOException {
        final String caller = task.task();
        final String project = task.project();
        if (!(new TaskIdentities(context).lookup(caller, project)
                instanceof TaskIdentities.Found)) {
            throw notItsOwn(caller, null);
        }
        for (final String parameter : new java.util.TreeSet<>(parameters.keySet())) {
            if (!START_PARAMETERS.contains(parameter)) {
                throw new VarlinkException(
                        INTERFACE + ".ParameterNotAllowed", Map.of("parameter", parameter));
            }
        }
        // Read at this call, never kept: a record that does not read holds no right.
        final TaskParts parent = partsOf(caller);
        if (parent == null || !parent.holds(Right.START)) {
            throw notCarried("Start");
        }
        final StartRequest asked = StartRequest.from(parameters);
        final Object token = new Object();
        final StartRequest held;
        try {
            // Before any other task's name is looked up: a start asking more is refused alike
            // whether or not a task of that name exists.
            final StartParts taken = childParts(project, asked);
            refuseBeyond(taken.parts(), parent);
            refuseProjectModeAndPrompt(project, parameters);
            refuseMinutes(parameters, asked, endpoint);
            final boolean unnamed = asked.named().isEmpty();
            // Chosen once, here: the name the request carries, the one moved on below and the note
            // a task is told are one value.
            final org.fuin.porelo.app.model.TaskNames.Chosen first =
                    unnamed ? TaskRequestMapper.unnamed(asked, context) : null;
            final LaunchRequest request = TaskRequestMapper.request(asked, context, first, task);
            synchronized (starting) {
                held =
                        reserve(
                                caller,
                                project,
                                endpoint,
                                parameters,
                                asked,
                                request,
                                first,
                                parent,
                                taken,
                                token);
            }
        } catch (final BadRequest bad) {
            // Judged where the start judged it before it read records.
            throw TypedMethods.invalid(bad);
        }
        try {
            // Credential preflight and its wait belong inside the reservation, before launch
            // effects.
            // The run's lines and answer are what Logs and Tail read: a section that allows neither
            // gets neither through Start.
            start.call(
                    task,
                    held,
                    released(token, readsTheRun(endpoint) ? replies : withoutTheRun(replies)));
        } finally {
            synchronized (starting) {
                starting.remove(token);
            }
        }
    }

    /** The project, the mode and the prompt a task's start may carry. */
    private static void refuseProjectModeAndPrompt(
            final String project, final Map<String, Object> parameters) {
        final String asked = VarlinkParameters.text(parameters, "project");
        if (!project.equals(asked)) {
            throw new VarlinkException(
                    INTERFACE + ".ProjectNotItsOwn", Map.of("project", asked, "own", project));
        }
        final Object mode = parameters.get("mode");
        if (mode != null
                && !(mode instanceof String named
                        && TaskMode.parse(named, TaskMode.SHELL) == TaskMode.UNATTENDED)) {
            throw new VarlinkException(
                    INTERFACE + ".UnattendedOnly", Map.of("mode", String.valueOf(mode)));
        }
        if (VarlinkParameters.absent(parameters, "prompt") == null) {
            // Without one the container stays up with no run to end it.
            throw new VarlinkException(INTERFACE + ".PromptRequired", Map.of());
        }
    }

    /** The minutes a start asks for, within what the endpoint allows. */
    private static void refuseMinutes(
            final Map<String, Object> parameters,
            final StartRequest asked,
            final McpEndpoint endpoint) {
        // Read as the daemon's own Start reads it, so both refuse the same values; a whole number
        // below one is this endpoint's own, shorter refusal.
        final java.util.OptionalInt whole =
                org.fuin.porelo.wire.varlink.VarlinkNumbers.wholeInt(parameters.get("minutes"));
        final int minutes =
                whole.isPresent() && whole.getAsInt() < 1 ? whole.getAsInt() : asked.minutesAsked();
        if (minutes < 1) {
            // Over before it began, the run would leave its container up.
            throw new VarlinkException(INTERFACE + ".RunTooShort", Map.of("minutes", minutes));
        }
        if (minutes > endpoint.minutes()) {
            throw new VarlinkException(
                    INTERFACE + ".RunTooLong",
                    Map.of("minutes", minutes, "limit", endpoint.minutes()));
        }
    }

    /** The task a start is made for: its name, its container and the note about its name. */
    private record Place(boolean found, String name, String container, @Nullable String said) {}

    /** The agent and model a start runs with. */
    private record Made(String runs, @Nullable String asks) {}

    /**
     * Settles the name, the container and the agent of one start, and counts it as the caller's;
     * called holding the lock on the starts.
     *
     * @return What the start is called with.
     */
    private StartRequest reserve(
            final String caller,
            final String project,
            final McpEndpoint endpoint,
            final Map<String, Object> parameters,
            final StartRequest asked,
            final LaunchRequest request,
            final org.fuin.porelo.app.model.TaskNames.@Nullable Chosen first,
            final TaskParts parent,
            final StartParts taken,
            final Object token)
            throws IOException {
        final boolean unnamed = asked.named().isEmpty();
        final TaskIdentities identities = new TaskIdentities(context);
        // As the launch names it: a task given by its container name is the same task.
        final var selected = identities.lookup(request.task(), project);
        if (selected instanceof TaskIdentities.Refused refused
                && refused.reason() != TaskIdentities.Reason.MISSING) {
            throw notItsOwn(request.task(), null);
        }
        if (selected instanceof TaskIdentities.Refused && ContainerName.isPorelo(request.task())) {
            throw notItsOwn(request.task(), null);
        }
        final Place place = placeOf(identities, project, request, first, selected, unnamed);
        if (beingStarted(place.container())) {
            throw new VarlinkException(
                    INTERFACE + ".AlreadyStarting", Map.of("task", place.container()));
        }
        // The name settled once: the start would otherwise pick an unnamed task's again, and
        // another than the one counted here once a task of that name exists.
        final StartRequest named =
                asked.settled(
                        !unnamed && place.found() ? place.container() : place.name(), unnamed);
        final String said = place.said();
        final Made made = madeWith(caller, endpoint, parameters, selected, place, parent, taken);
        countStart(caller, endpoint, place.container(), token);
        return (said == null ? named : named.withNameNote(said))
                .withAgent(made.runs(), made.asks());
    }

    private Place placeOf(
            final TaskIdentities identities,
            final String project,
            final LaunchRequest request,
            final org.fuin.porelo.app.model.TaskNames.@Nullable Chosen first,
            final TaskIdentities.Result selected,
            final boolean unnamed)
            throws IOException {
        final String picked =
                selected instanceof TaskIdentities.Found found
                        ? found.identity().task()
                        : request.task();
        String name = picked;
        int at = 1;
        org.fuin.porelo.app.model.TaskNames.Chosen chosen =
                first != null ? first : org.fuin.porelo.app.model.TaskNames.Chosen.free(picked);
        // Unnamed, past the name another start picked and has not made yet.
        while (unnamed) {
            final String holder = heldBy(identities, project, name, request.shortName());
            if (holder == null) {
                break;
            }
            name = picked + "-" + (++at);
            chosen = chosen.movedOn(name, holder);
        }
        // Said to the caller as to a person: a task starting another one is as misled by a name it
        // did not get.
        final String said = unnamed ? chosen.note() : null;
        final String container =
                !unnamed && selected instanceof TaskIdentities.Found found
                        ? found.identity().container()
                        : newContainer(project, name, request.shortName());
        return new Place(selected instanceof TaskIdentities.Found, name, container, said);
    }

    /** The agent and model a start runs with, those a task brought back was made with. */
    private Made madeWith(
            final String caller,
            final McpEndpoint endpoint,
            final Map<String, Object> parameters,
            final TaskIdentities.Result selected,
            final Place place,
            final TaskParts parent,
            final StartParts taken) {
        final String agent = VarlinkParameters.text(parameters, "agent");
        final String model = VarlinkParameters.text(parameters, "model");
        String runs = agent;
        @Nullable String asks = model.isEmpty() ? null : model;
        final TaskProfile existing = recorded(place.container());
        if (existing != null) {
            if (!(selected instanceof TaskIdentities.Found)) {
                throw notItsOwn(place.container(), existing.parent());
            }
            if (!caller.equals(existing.parent())) {
                // Bringing back a task it did not start would run its prompt in another's work.
                throw notItsOwn(place.container(), existing.parent());
            }
            refuseBroughtBack(place.container(), parent, taken);
            final String made = existing.agent() == null ? "" : existing.agent();
            if (!agent.isEmpty() && !agent.equals(made)
                    || !model.isEmpty() && !model.equals(existing.model())) {
                throw new VarlinkException(
                        INTERFACE + ".MadeWithAnother",
                        Map.of(
                                "task",
                                place.container(),
                                "agent",
                                made,
                                "model",
                                existing.model() == null ? "" : existing.model()));
            }
            runs = made;
            asks = existing.model();
        }
        if (runs.isEmpty() || !endpoint.allows(runs, asks)) {
            throw new VarlinkException(
                    INTERFACE + ".AgentNotAllowed",
                    Map.of(
                            "agent",
                            runs,
                            "model",
                            asks == null ? "" : asks,
                            "allowed",
                            endpoint.allowed()));
        }
        return new Made(runs, asks);
    }

    /** Brought back with the parts it recorded, which stay within its parent's. */
    private void refuseBroughtBack(
            final String container, final TaskParts parent, final StartParts taken) {
        final TaskParts kept = partsOf(container);
        if (kept == null) {
            throw new VarlinkException(
                    INTERFACE + ".StartRuleBroken",
                    Map.of(
                            "rule",
                            TaskParts.EXCEEDS_PARENT,
                            "detail",
                            "no recorded parts that read"));
        }
        // A member the start names must be the recorded one; one it leaves out keeps it.
        if (taken.asked().changes(kept)) {
            throw new VarlinkException(INTERFACE + ".RightsChanged", Map.of());
        }
        refuseBeyond(kept, parent);
    }

    /** Each start running counts once, and a running child once unless a start holds it. */
    private void countStart(
            final String caller,
            final McpEndpoint endpoint,
            final String container,
            final Object token) {
        int running = 0;
        final Set<String> counted = new HashSet<>();
        for (final Starting other : starting.values()) {
            if (other.caller().equals(caller)) {
                running++;
                counted.add(other.container());
            }
        }
        for (final String child : children(caller)) {
            if (!counted.contains(child) && !child.equals(container)) {
                running++;
            }
        }
        if (running + 1 > endpoint.tasks()) {
            throw new VarlinkException(
                    INTERFACE + ".ChildLimitReached",
                    Map.of("parent", caller, "running", running, "limit", endpoint.tasks()));
        }
        starting.put(token, new Starting(caller, container));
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
        if (!(new org.fuin.porelo.app.base.TaskIdentities(context).lookup(container, project)
                instanceof org.fuin.porelo.app.base.TaskIdentities.Found found)) {
            throw new VarlinkException(
                    INTERFACE + ".TaskUncertified",
                    Map.of("reason", "the identity of " + container + " cannot be read"));
        }
        final org.fuin.porelo.app.base.TaskIdentity identity = found.identity();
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
        return !WRITING.contains(method) || EndpointRights.carries(partsOf(caller.task()), method);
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
     * caller's recorded place: {@code Pending} shows that push's row alone, the other two refuse
     * any other name as {@code NoSuchPush} before the gate is asked. A caller at a pull request, or
     * without a place, sees no waiting push; one pinned to a head sees that commit and no newer
     * one; a page names the commit checked or is {@code NoSuchPush}. A base to compare with is the
     * place's own history alone: nothing under {@code refs/porelo/}, and only an ancestor of the
     * commit read.
     *
     * @param caller The task its socket established for the call, handed on to the method.
     * @param method The method called.
     * @param parameters What the call carries.
     * @param replies Where its answer goes.
     * @param call The method itself.
     * @throws IOException When the answer cannot be sent.
     */
    void atItsPlace(
            final Caller.Task caller,
            final String method,
            final Map<String, Object> parameters,
            final VarlinkServer.Replies replies,
            final VarlinkServer.Method call)
            throws IOException {
        final String project = caller.project();
        final RunPlace recorded = RunPlace.recordedPlace(context, caller.task());
        final RunPlace place =
                recorded != null
                                && recorded.pullRequest() == null
                                && java.util.Objects.equals(
                                        RunPlace.otherThanOwn(project, recorded.repository()),
                                        RunPlace.otherThanOwn(
                                                project,
                                                VarlinkParameters.text(parameters, "repository")))
                        ? recorded
                        : null;
        if ("Pending".equals(method)) {
            call.call(caller, parameters, onlyAt(place, replies));
            return;
        }
        if (place == null || !place.name().equals(VarlinkParameters.text(parameters, "name"))) {
            throw noSuchPush();
        }
        final String against = VarlinkParameters.text(parameters, "against");
        if (namesPoreloRef(against)) {
            throw againstRefused();
        }
        final GitGate gate = PoreloDaemon.gate(parameters, context);
        final GitGate.Waiting waiting = gate.waiting(place.name());
        final RunPlace.Pin pin = place.pinned();
        if (waiting == null || (pin != null && !pin.head().equals(waiting.commit()))) {
            // Never the gate's own answer, which names the pushes that do wait.
            throw noSuchPush();
        }
        final String head = waiting.commit();
        // The base checked when the call named one, by its commit.
        String base = null;
        if ("ReviewPage".equals(method)) {
            // The commit checked, never one the push moved to before the gate reads it: the gate
            // pages whatever head it then finds, so long as the call names that one.
            if (!head.equals(VarlinkParameters.text(parameters, "commit").strip())) {
                throw noSuchPush();
            }
            if (!against.isEmpty() && !gate.contains(head, against)) {
                throw againstRefused();
            }
        } else if (!against.isBlank()) {
            try {
                base = gate.namedBase(against);
            } catch (GateException ex) {
                throw againstRefused();
            }
            if (!gate.contains(head, base)) {
                throw againstRefused();
            }
        }
        try {
            if ("Review".equals(method)) {
                // Review is handed its request as read, its base the commit checked, never the
                // name again: a ref moved since would read past it.
                final ReviewRequest review = TypedMethods.read(GateRequests.REVIEW, parameters);
                TypedMethods.handler(call, GateRequests.REVIEW)
                        .call(
                                caller,
                                base == null ? review : review.withAgainst(base),
                                ofCommit(head, replies));
            } else {
                call.call(caller, parameters, ofCommit(head, replies));
            }
        } catch (GateException ex) {
            if (gate.waiting(place.name()) == null) {
                throw noSuchPush();
            }
            throw ex;
        }
    }

    /**
     * Returns replies whose last one first ends the start's reservation: a caller told the start
     * ended may start the task again at once, before the start's thread has returned.
     *
     * @param token The start's place among those starting.
     * @param replies Where the replies go.
     * @return The replies to answer through.
     */
    private VarlinkServer.Replies released(
            final Object token, final VarlinkServer.Replies replies) {
        return new VarlinkServer.Replies() {
            @Override
            public void more(final Map<String, Object> parameters) throws IOException {
                replies.more(parameters);
            }

            @Override
            public void last(final Map<String, Object> parameters) throws IOException {
                synchronized (starting) {
                    starting.remove(token);
                }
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
     * Says what holds an unnamed start's name, under the starts' lock.
     *
     * @param identities The machine's tasks.
     * @param project The project.
     * @param name The name asked.
     * @param shortName The start's short spelling.
     * @return {@code the task <name>}, {@code a start reserving it}, or {@code null} when the name
     *     is free.
     * @throws IOException When the reservations cannot be read.
     */
    private @Nullable String heldBy(
            final TaskIdentities identities,
            final String project,
            final String name,
            final @Nullable String shortName)
            throws IOException {
        if (beingStarted(newContainer(project, name, shortName))
                || new TaskReservations(context).tasks(project).contains(name)) {
            return "a start reserving it";
        }
        return identities.lookup(name, project) instanceof TaskIdentities.Refused refusal
                        && refusal.reason() == TaskIdentities.Reason.MISSING
                ? null
                : "the task " + name;
    }

    /** Tells whether a start running now makes or brings back a container; under its lock. */
    private boolean beingStarted(final String container) {
        for (final Starting other : starting.values()) {
            if (other.container().equals(container)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns a task's record: where the running task keeps it, or else where it is kept across a
     * reboot, before a resume puts it back.
     */
    private @Nullable TaskProfile recorded(final String container) {
        final TaskProfile profile =
                TaskProfile.readFrom(context.paths().tasks().containerState(container));
        return profile != null
                ? profile
                : TaskProfile.readFrom(context.paths().tasks().taskRecord(container));
    }

    /** The caller's tasks that are running, by container name. */
    private Set<String> children(final String caller) {
        final Set<String> children = new HashSet<>();
        for (final TaskInventory.Task task : inventory.tasks()) {
            if (!task.running()) {
                continue;
            }
            final TaskProfile profile =
                    TaskProfile.readFrom(context.paths().tasks().containerState(task.name()));
            if (profile != null
                    && caller.equals(profile.parent())
                    && new TaskIdentities(context).lookup(task.name(), null)
                            instanceof TaskIdentities.Found) {
                children.add(task.name());
            }
        }
        return children;
    }

    /**
     * Refuses a call naming a task that is not the caller's own: one whose recorded parent is
     * another task or none, or, where the caller may name itself, not the caller either.
     *
     * @param from The caller, as its socket established it for the call.
     * @param parameters The call's parameters; a {@code task} left out names none.
     * @param itself Whether the caller may name itself.
     */
    void own(final Caller.Task from, final Map<String, Object> parameters, final boolean itself) {
        final String caller = from.task();
        final String task = VarlinkParameters.text(parameters, "task");
        final TaskIdentities identities = new TaskIdentities(context);
        final var source = identities.lookup(caller, null);
        if (!(source instanceof TaskIdentities.Found own)) {
            throw notItsOwn(task, null);
        }
        final var target = identities.lookup(task, own.identity().project());
        if (!(target instanceof TaskIdentities.Found found)
                || !task.equals(found.identity().container())) {
            throw notItsOwn(task, null);
        }
        if (itself && task.equals(caller)) {
            return;
        }
        final TaskProfile profile = recorded(task);
        final String parent = profile == null ? null : profile.parent();
        if (!caller.equals(parent)) {
            throw notItsOwn(task, parent);
        }
    }

    private static VarlinkException notItsOwn(final String task, final @Nullable String parent) {
        return new VarlinkException(
                INTERFACE + ".NotItsOwn",
                Map.of("task", task, "parent", parent == null ? "" : parent));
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

        /** Refuses a call that names a project other than the caller's own, or none. */
        private static void refuseAnotherProject(
                final Caller.Task caller, final Map<String, Object> parameters) {
            final String asked = VarlinkParameters.text(parameters, "project");
            if (!caller.project().equals(asked)) {
                throw new VarlinkException(
                        INTERFACE + ".ProjectNotItsOwn",
                        Map.of("project", asked, "own", caller.project()));
            }
        }

        @Override
        public VarlinkServer method(
                final String name, final Allowed allowed, final VarlinkServer.Method method) {
            return super.method(name, allowed, guarded(name, method));
        }

        @Override
        public VarlinkServer method(
                final String iface,
                final String name,
                final Allowed allowed,
                final VarlinkServer.Method method) {
            return super.method(iface, name, allowed, guarded(name, method));
        }

        @Override
        public VarlinkServer methodEndingWithItsCaller(
                final String name, final Allowed allowed, final VarlinkServer.Method method) {
            return super.methodEndingWithItsCaller(name, allowed, guarded(name, method));
        }

        @Override
        public VarlinkServer methodEndingWithItsCaller(
                final String iface,
                final String name,
                final Allowed allowed,
                final VarlinkServer.Method method) {
            return super.methodEndingWithItsCaller(iface, name, allowed, guarded(name, method));
        }

        /** One call as a guard below runs it: told the task it comes from. */
        @FunctionalInterface
        private interface TaskCall {
            void call(
                    Caller.Task caller,
                    Map<String, Object> parameters,
                    VarlinkServer.Replies replies)
                    throws IOException;
        }

        /**
         * Wraps a method in the file's check first, then in what holds it to the caller; each guard
         * reads the task the call was handed and hands the same one on.
         */
        private VarlinkServer.Method guarded(
                final String name, final VarlinkServer.Method registered) {
            // A task that reads another's work is answered what concerns itself and its place;
            // cut before the project's own cut, so a change of another task changes no answer.
            final VarlinkServer.Method method =
                    ReaderCuts.METHODS.contains(name)
                            ? (caller, parameters, replies) ->
                                    registered.call(
                                            caller,
                                            parameters,
                                            ReaderCuts.of(
                                                    context, asTask(caller, name), name, replies))
                            : registered;
            // Every method is registered and the file is asked at the call, so a later open can
            // allow a method or take it away; one not allowed answers as an unregistered one does.
            final TaskCall held;
            if (TaskRequests.START.method().equals(name)) {
                final TypedMethods.Handler<StartRequest> typed =
                        TypedMethods.handler(registered, TaskRequests.START);
                held =
                        (caller, parameters, replies) ->
                                start(caller, ALLOWED.get(), parameters, replies, typed);
            } else if ("Stop".equals(name) || takingATask.contains(name)) {
                // A stop takes its children alone; any other call naming a task, the caller too.
                final boolean itself = !"Stop".equals(name);
                // A method naming a task and a project, as Peers does, is held by both.
                final boolean alsoProject = takingAProject.contains(name);
                held =
                        (caller, parameters, replies) -> {
                            own(caller, parameters, itself);
                            if (alsoProject) {
                                refuseAnotherProject(caller, parameters);
                            }
                            method.call(caller, parameters, replies);
                        };
            } else if (AT_ITS_PLACE.contains(name)) {
                held =
                        (caller, parameters, replies) -> {
                            refuseAnotherProject(caller, parameters);
                            atItsPlace(caller, name, parameters, replies, method);
                        };
            } else if (takingAProject.contains(name)) {
                held =
                        (caller, parameters, replies) -> {
                            refuseAnotherProject(caller, parameters);
                            method.call(caller, parameters, replies);
                        };
            } else if ("Prompts".equals(name)) {
                // Every task's questions come through the daemon's stream; a task's agent reads
                // its own project's, as it lists only them.
                held =
                        (caller, parameters, replies) ->
                                method.call(
                                        caller,
                                        parameters,
                                        ownPrompts(context, caller.project(), replies));
            } else if (HELD.contains(name)) {
                held =
                        (caller, parameters, replies) -> {
                            throw heldFromATask(caller.project());
                        };
            } else if ("Ecosystems".equals(name)) {
                held =
                        (caller, parameters, replies) -> {
                            if (!VarlinkParameters.text(parameters, "checkout").isEmpty()) {
                                throw heldFromATask(caller.project());
                            }
                            method.call(caller, parameters, replies);
                        };
            } else if (PROJECT_ROWS.contains(name)) {
                held =
                        (caller, parameters, replies) ->
                                method.call(
                                        caller,
                                        parameters,
                                        ownRows(
                                                row -> caller.project().equals(row.get("project")),
                                                replies));
            } else if (TASK_ROWS.contains(name)) {
                held =
                        (caller, parameters, replies) ->
                                method.call(
                                        caller,
                                        parameters,
                                        ownRows(ofItsTasks(context, caller.project()), replies));
            } else if (PROJECT_LISTS.contains(name)) {
                // A task's agent reads its own project's row, not the person's every project.
                held =
                        (caller, parameters, replies) ->
                                method.call(
                                        caller,
                                        parameters,
                                        ownProjectRows(caller.project(), replies));
            } else if (TASK_LISTS.contains(name)) {
                // The person's every task is theirs to read; a task's agent reads its own
                // project's.
                held =
                        (caller, parameters, replies) ->
                                method.call(
                                        caller,
                                        parameters,
                                        ownProject(
                                                context,
                                                caller.project(),
                                                readsTheRun(ALLOWED.get()),
                                                replies));
            } else {
                held = method::call;
            }
            return (caller, parameters, replies) -> {
                // The task this call comes from, as the socket established it for this call; a
                // call already running keeps the one it was handed.
                final Caller.Task task = asTask(caller, name);
                final McpEndpoint allowed = endpoint;
                // The file's section is the project's bound; the task's recorded rights, read at
                // each call, decide within it.
                if (!policy.allows(allowed, name) || !carries(task, name)) {
                    throw notCarried(name);
                }
                ScopedValue.where(ALLOWED, allowed)
                        .call(
                                () -> {
                                    held.call(task, parameters, replies);
                                    return null;
                                });
            };
        }
    }

    /**
     * The name a new task of the project is made under, as the launch makes it. A project that
     * cannot be read, or a name too long for one, gets the old spelling here: the start refuses it,
     * and until then it only keys the starts in flight.
     */
    private String newContainer(String project, String task, @Nullable String taskShort) {
        try {
            return context.tasks()
                    .containerName(
                            ProjectReader.read(
                                    org.fuin.porelo.app.model.ProjectSource.require(
                                            context, project)),
                            task,
                            taskShort);
        } catch (ProjectException | IllegalArgumentException unreadable) {
            return ContainerName.contract(project, task);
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
