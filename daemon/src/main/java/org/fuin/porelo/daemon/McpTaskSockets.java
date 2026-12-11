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
import static org.fuin.porelo.daemon.ReplyFilters.settled;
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
import static org.fuin.porelo.daemon.TaskRightsPolicy.fileAllows;
import static org.fuin.porelo.daemon.TaskRightsPolicy.namesPoreloRef;
import static org.fuin.porelo.daemon.TaskRightsPolicy.noSuchPush;
import static org.fuin.porelo.daemon.TaskRightsPolicy.readsTheRun;
import static org.fuin.porelo.daemon.TaskRightsPolicy.refusals;
import static org.fuin.porelo.daemon.TaskRightsPolicy.refuseBeyond;
import static org.fuin.porelo.daemon.TaskRightsPolicy.takingAProject;
import static org.fuin.porelo.daemon.TaskRightsPolicy.takingATask;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.fuin.porelo.app.base.McpDaemonSockets;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.TaskIdentities;
import org.fuin.porelo.app.base.TaskReservations;
import org.fuin.porelo.app.model.EndpointRights;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.LaunchRequest;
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
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * The per-task daemon sockets {@code porelod} serves a task's {@code porelo-mcp} on, one per task
 * its project's signed file allows an endpoint.
 *
 * <p><strong>The caller is the socket.</strong> Each socket is bound to one task, and every call on
 * it runs as that task: the methods take the caller from {@link #caller()}, which only this sets,
 * never from a field a call carries. So what {@code porelo-mcp} says, or what the agent behind it
 * asks it to say, names no other task.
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

    /** The task a call came in on, bound for the call's length on a task's socket alone. */
    private static final ScopedValue<String> CALLER = ScopedValue.newInstance();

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
     * Returns the task whose socket the running call came in on.
     *
     * @return Its container name, or {@code null} on the person's own socket or outside a call.
     */
    static @Nullable String caller() {
        return CALLER.isBound() ? CALLER.get() : null;
    }

    /**
     * Runs something as a task's socket runs a call.
     *
     * @param task The caller.
     * @param body What to run.
     */
    static void as(final String task, final Runnable body) {
        ScopedValue.where(CALLER, task).run(body);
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
        final List<String> refused = refusals(endpoint.methods());
        if (!refused.isEmpty()) {
            // Refused before anything changes: a served socket keeps what it allowed.
            throw new IOException(
                    "project '" + project + "' cannot give a task an endpoint: " + refused);
        }
        final Served served = open.get(task);
        if (served != null) {
            served.server().allow(endpoint);
            return Optional.of(socketOf(task));
        }
        final Path socket = socketOf(task);
        final TaskSocket server;
        try {
            server = new TaskSocket(socket, task, project, endpoint, takingATask());
        } catch (VarlinkException ex) {
            throw new IOException(ex.getMessage(), ex);
        }
        final Thread thread;
        final ReadingSweep sweep = new ReadingSweep(context.limits().polling(ReadingSweep.EVERY));
        // Whatever ends this early, an Error too, leaves no sweep on the shared timer.
        boolean opened = false;
        try {
            try {
                server.allow(endpoint);
                server.reporting(org.fuin.porelo.app.base.PoreloVersion.version());
                PoreloDaemon.register(
                        server, context, inventory, control, signIns, sweep, reviews, false);
                // Registered on a task's own socket alone, and answered only while its file allows.
                // The owner's: this socket's source names every caller it lets through the owner,
                // so the task's porelo-mcp calls as the owner, and a task's kind would refuse it.
                server.method(
                        "SignFor",
                        org.fuin.porelo.wire.varlink.Allowed.OWNER,
                        (parameters, replies) ->
                                replies.last(
                                        signFor(
                                                context,
                                                task,
                                                project,
                                                ALLOWED.get(),
                                                parameters)));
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
            final String caller,
            final String project,
            final McpEndpoint endpoint,
            final Map<String, Object> parameters,
            final VarlinkServer.Replies replies,
            final VarlinkServer.Method start)
            throws IOException {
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
        // Before any other task's name is looked up: a start asking more is refused alike whether
        // or not a task of that name exists.
        final StartParts taken = childParts(project, parameters);
        refuseBeyond(taken.parts(), parent);
        refuseProjectModeAndPrompt(project, parameters);
        refuseMinutes(parameters, endpoint);
        final boolean unnamed = VarlinkParameters.text(parameters, "task").isEmpty();
        // Chosen once, here: the name the request carries, the one moved on below and the note a
        // task is told are one value.
        final org.fuin.porelo.app.model.TaskNames.Chosen first =
                unnamed ? TaskRequestMapper.unnamed(parameters, context) : null;
        final LaunchRequest request = TaskRequestMapper.request(parameters, context, first);
        final Object token = new Object();
        final Map<String, Object> held;
        synchronized (starting) {
            held =
                    reserve(
                            caller,
                            project,
                            endpoint,
                            parameters,
                            request,
                            first,
                            parent,
                            taken,
                            token);
        }
        try {
            // Credential preflight and its wait belong inside the reservation, before launch
            // effects.
            // The run's lines and answer are what Logs and Tail read: a section that allows neither
            // gets neither through Start.
            start.call(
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
            final Map<String, Object> parameters, final McpEndpoint endpoint) {
        // Read as the daemon's own Start reads it, so both refuse the same values; a whole number
        // below one is this endpoint's own, shorter refusal.
        final java.util.OptionalInt whole =
                org.fuin.porelo.wire.varlink.VarlinkNumbers.wholeInt(parameters.get("minutes"));
        final int minutes =
                whole.isPresent() && whole.getAsInt() < 1
                        ? whole.getAsInt()
                        : VarlinkParameters.minutes(parameters);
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
    private Map<String, Object> reserve(
            final String caller,
            final String project,
            final McpEndpoint endpoint,
            final Map<String, Object> parameters,
            final LaunchRequest request,
            final org.fuin.porelo.app.model.TaskNames.@Nullable Chosen first,
            final TaskParts parent,
            final StartParts taken,
            final Object token)
            throws IOException {
        final boolean unnamed = VarlinkParameters.text(parameters, "task").isEmpty();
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
        final Map<String, Object> held =
                settled(
                        new LinkedHashMap<>(parameters),
                        !unnamed && place.found() ? place.container() : place.name(),
                        unnamed);
        if (place.said() != null) {
            held.put(TaskRequestMapper.NAME_NOTE, new TaskRequestMapper.Own(place.said()));
        }
        final Made made = madeWith(caller, endpoint, parameters, selected, place, parent, taken);
        held.put("agent", made.runs());
        if (made.asks() != null) {
            held.put("model", made.asks());
        }
        countStart(caller, endpoint, place.container(), token);
        return held;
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
     * @param container The socket's task, by its container name.
     * @param project The socket's project.
     * @param endpoint What the project's file allows now, whose {@code signed} lists the services.
     * @param parameters The call's {@code service} and {@code bytes}.
     * @return The reply: the armored signature and the principal it names.
     */
    private static Map<String, Object> signFor(
            final PoreloContext context,
            final String container,
            final String project,
            final McpEndpoint endpoint,
            final Map<String, Object> parameters) {
        final String service = VarlinkParameters.text(parameters, "service");
        if (!McpEndpoint.SERVICE.matcher(service).matches()) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "service"));
        }
        if (!endpoint.signsFor(service)) {
            throw new VarlinkException(INTERFACE + ".ServiceNotSigned", Map.of("service", service));
        }
        final byte[] bytes;
        try {
            bytes =
                    java.util.Base64.getDecoder()
                            .decode(VarlinkParameters.text(parameters, "bytes"));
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
     * @param task The task's container.
     * @param method The method, without the interface.
     * @return Whether its rights allow it.
     */
    boolean carries(final String task, final String method) {
        return !WRITING.contains(method) || EndpointRights.carries(partsOf(task), method);
    }

    /** A method the endpoint does not carry, answered as one it does not have. */
    private static VarlinkException notCarried(final String method) {
        return new VarlinkException(
                "org.varlink.service.MethodNotFound", Map.of("method", INTERFACE + "." + method));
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
    private StartParts childParts(final String project, final Map<String, Object> parameters) {
        final String repository = VarlinkParameters.text(parameters, "repository");
        return RunPlaces.taken(
                context,
                parameters,
                org.fuin.porelo.app.model.ProjectSource.require(context, project),
                VarlinkParameters.text(parameters, "task"),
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
     * @param caller The task.
     * @param project Its project.
     * @param method The method called.
     * @param parameters What the call carries.
     * @param replies Where its answer goes.
     * @param call The method itself.
     * @throws IOException When the answer cannot be sent.
     */
    void atItsPlace(
            final String caller,
            final String project,
            final String method,
            final Map<String, Object> parameters,
            final VarlinkServer.Replies replies,
            final VarlinkServer.Method call)
            throws IOException {
        final RunPlace recorded = RunPlace.recordedPlace(context, caller);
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
            call.call(parameters, onlyAt(place, replies));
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
        final Map<String, Object> held = new LinkedHashMap<>(parameters);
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
            final String base;
            try {
                base = gate.namedBase(against);
            } catch (GateException ex) {
                throw againstRefused();
            }
            if (!gate.contains(head, base)) {
                throw againstRefused();
            }
            // The commit checked, not the name again: a ref moved since would read past it.
            held.put("against", base);
        }
        try {
            call.call(held, ofCommit(head, replies));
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
     * @param caller The caller.
     * @param parameters The call's parameters; a {@code task} left out names none.
     * @param itself Whether the caller may name itself.
     */
    void own(final String caller, final Map<String, Object> parameters, final boolean itself) {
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
     * One task's socket: a server that keeps only the methods its file allows, each run as the
     * task, with a start held to the file, and a stop or any other call naming a task held to the
     * task's own.
     */
    private final class TaskSocket extends VarlinkServer {

        private final String task;
        private final String project;

        /** What the file allowed at the socket's last open; each call reads it once, as ALLOWED. */
        private volatile McpEndpoint endpoint;

        private final Set<String> takingATask;
        private final Set<String> takingAProject = takingAProject();

        TaskSocket(
                final Path socket,
                final String task,
                final String project,
                final McpEndpoint endpoint,
                final Set<String> takingATask) {
            super(socket, INTERFACE, org.fuin.porelo.core.process.SocketPeer::read);
            this.task = task;
            this.project = project;
            this.endpoint = endpoint;
            this.takingATask = Set.copyOf(takingATask);
            // Every method registered here names which callers it answers.
            requiringAllowed();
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
                if (carries(task, method)) {
                    kept.add(method);
                }
            }
            if (!now.signed().isEmpty()) {
                kept.add(SIGN_FOR);
            }
            describedBy(cut(PoreloDaemon.description(), kept));
        }

        /** Refuses a call that names a project other than the caller's own, or none. */
        private void refuseAnotherProject(final Map<String, Object> parameters) {
            final String asked = VarlinkParameters.text(parameters, "project");
            if (!project.equals(asked)) {
                throw new VarlinkException(
                        INTERFACE + ".ProjectNotItsOwn", Map.of("project", asked, "own", project));
            }
        }

        @Override
        public VarlinkServer method(final String name, final VarlinkServer.Method method) {
            return super.method(name, guarded(name, method));
        }

        @Override
        public VarlinkServer methodEndingWithItsCaller(
                final String name, final VarlinkServer.Method method) {
            // Review and ReviewPage come this way: unguarded, they answered past the file and
            // read another project's gate.
            return super.methodEndingWithItsCaller(name, guarded(name, method));
        }

        @Override
        public VarlinkServer method(
                final String name,
                final org.fuin.porelo.wire.varlink.Allowed allowed,
                final VarlinkServer.Method method) {
            return super.method(name, allowed, guarded(name, method));
        }

        @Override
        public VarlinkServer method(
                final String iface,
                final String name,
                final org.fuin.porelo.wire.varlink.Allowed allowed,
                final VarlinkServer.Method method) {
            return super.method(iface, name, allowed, guarded(name, method));
        }

        @Override
        public VarlinkServer methodEndingWithItsCaller(
                final String name,
                final org.fuin.porelo.wire.varlink.Allowed allowed,
                final VarlinkServer.Method method) {
            return super.methodEndingWithItsCaller(name, allowed, guarded(name, method));
        }

        @Override
        public VarlinkServer methodEndingWithItsCaller(
                final String iface,
                final String name,
                final org.fuin.porelo.wire.varlink.Allowed allowed,
                final VarlinkServer.Method method) {
            return super.methodEndingWithItsCaller(iface, name, allowed, guarded(name, method));
        }

        /** Wraps a method in the file's check first, then in what holds it to the caller. */
        private VarlinkServer.Method guarded(
                final String name, final VarlinkServer.Method registered) {
            // A task that reads another's work is answered what concerns itself and its place;
            // cut before the project's own cut, so a change of another task changes no answer.
            final VarlinkServer.Method method =
                    ReaderCuts.METHODS.contains(name)
                            ? (parameters, replies) ->
                                    registered.call(
                                            parameters, ReaderCuts.of(context, task, name, replies))
                            : registered;
            // Every method is registered and the file is asked at the call, so a later open can
            // allow a method or take it away; one not allowed answers as an unregistered one does.
            final VarlinkServer.Method held;
            if ("Start".equals(name)) {
                held =
                        (parameters, replies) ->
                                start(task, project, ALLOWED.get(), parameters, replies, method);
            } else if ("Stop".equals(name) || takingATask.contains(name)) {
                // A stop takes its children alone; any other call naming a task, the caller too.
                final boolean itself = !"Stop".equals(name);
                // A method naming a task and a project, as Peers does, is held by both.
                final boolean alsoProject = takingAProject.contains(name);
                held =
                        (parameters, replies) -> {
                            own(task, parameters, itself);
                            if (alsoProject) {
                                refuseAnotherProject(parameters);
                            }
                            method.call(parameters, replies);
                        };
            } else if (AT_ITS_PLACE.contains(name)) {
                held =
                        (parameters, replies) -> {
                            refuseAnotherProject(parameters);
                            atItsPlace(task, project, name, parameters, replies, method);
                        };
            } else if (takingAProject.contains(name)) {
                held =
                        (parameters, replies) -> {
                            refuseAnotherProject(parameters);
                            method.call(parameters, replies);
                        };
            } else if ("Prompts".equals(name)) {
                // Every task's questions come through the daemon's stream; a task's agent reads
                // its own project's, as it lists only them.
                held =
                        (parameters, replies) ->
                                method.call(parameters, ownPrompts(context, project, replies));
            } else if (HELD.contains(name)) {
                held =
                        (parameters, replies) -> {
                            throw heldFromATask(project);
                        };
            } else if ("Ecosystems".equals(name)) {
                held =
                        (parameters, replies) -> {
                            if (!VarlinkParameters.text(parameters, "checkout").isEmpty()) {
                                throw heldFromATask(project);
                            }
                            method.call(parameters, replies);
                        };
            } else if (PROJECT_ROWS.contains(name)) {
                held =
                        (parameters, replies) ->
                                method.call(
                                        parameters,
                                        ownRows(
                                                row -> project.equals(row.get("project")),
                                                replies));
            } else if (TASK_ROWS.contains(name)) {
                held =
                        (parameters, replies) ->
                                method.call(
                                        parameters, ownRows(ofItsTasks(context, project), replies));
            } else if (PROJECT_LISTS.contains(name)) {
                // A task's agent reads its own project's row, not the person's every project.
                held =
                        (parameters, replies) ->
                                method.call(parameters, ownProjectRows(project, replies));
            } else if (TASK_LISTS.contains(name)) {
                // The person's every task is theirs to read; a task's agent reads its own
                // project's.
                held =
                        (parameters, replies) ->
                                method.call(
                                        parameters,
                                        ownProject(
                                                context,
                                                project,
                                                readsTheRun(ALLOWED.get()),
                                                replies));
            } else {
                held = method;
            }
            return (parameters, replies) -> {
                final McpEndpoint allowed = endpoint;
                // The file's section is the project's bound; the task's recorded rights, read at
                // each call, decide within it.
                if (!fileAllows(allowed, name) || !carries(task, name)) {
                    throw notCarried(name);
                }
                ScopedValue.where(CALLER, task)
                        .where(ALLOWED, allowed)
                        .call(
                                () -> {
                                    held.call(parameters, replies);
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
                    .ifPresent(endpoint -> refused.addAll(refusals(endpoint.methods())));
        } catch (ProjectException ex) {
            // Refused already, as the machine's check reads the same file.
        }
        final Map<String, Object> answer = new LinkedHashMap<>(checked);
        answer.put("refused", List.copyOf(refused));
        return answer;
    }
}
