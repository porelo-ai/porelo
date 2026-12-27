package org.fuin.porelo.app.task;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.model.StartRules;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.contracts.daemon.common.ToolGrant;
import org.fuin.porelo.contracts.daemon.taskcontrol.Mode;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.core.project.McpEndpoint;
import org.fuin.porelo.core.project.ToolRelease;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/**
 * Decides whether a task may start the task it asks for over its socket, and reserves the start's
 * place among the caller's children in the same step: a prompt run unattended, in the caller's own
 * project, with only the parameters a task may set, within the caller's own parts and the project
 * file's limits, and a task brought back only when it is the caller's, with the parts it recorded
 * and the agent and model it was made with.
 *
 * <p>The check of the limit of children and the reservation happen under one lock, so two starts at
 * once never both take a limit's last place. The caller's own record is read at each call.
 */
public final class ChildStartAdmission {

    /**
     * The parameters a start over a task's socket may carry; any other is refused by name. What
     * widens what the started task may reach, hold or spend is the file's or the person's: its
     * clearance, gate, credentials, upstream, token, provider and subagents, and so are a removal,
     * a certificate and a start that returns before its run. The started task's parts may be named,
     * each held to what the calling task holds.
     */
    public static final Set<String> PARAMETERS =
            Set.of(
                    "rights",
                    "toolGrants",
                    "readLanded",
                    "projectServices",
                    "task",
                    "project",
                    "repository",
                    "branch",
                    "from",
                    "prompt",
                    "agent",
                    "model",
                    "effort",
                    "minutes",
                    "mode",
                    "maxTurns",
                    "parameters",
                    "dryRun",
                    "steps");

    /** What the admission reads of the machine's tasks, each read at the call. */
    public interface Records {

        /**
         * Looks a task up as its identity records it.
         *
         * @param task The task's name or container.
         * @param project The project it must belong to, or {@code null} for any.
         * @return What the records say.
         */
        TaskIdentities.Result lookup(String task, @Nullable String project);

        /**
         * Returns the parts a task's start recorded.
         *
         * @param task The task's container.
         * @return They, or {@code null} when none are recorded or they do not read.
         */
        @Nullable TaskParts parts(String task);

        /**
         * Returns what a task's record says it was made with and by whom.
         *
         * @param container The task's container.
         * @return It, or {@code null} when no record reads.
         */
        @Nullable Made made(String container);

        /**
         * Returns the caller's children that run now and whose identity is found.
         *
         * @param caller The caller's container.
         * @return Their containers.
         */
        Set<String> runningChildren(String caller);

        /**
         * Tells whether another start of the project reserved a name and has not made it yet.
         *
         * @param project The project.
         * @param name The name.
         * @return Whether it is reserved.
         * @throws IOException When the reservations cannot be read.
         */
        boolean reserved(String project, String name) throws IOException;

        /**
         * Returns the container a new task of the project is made under.
         *
         * @param project The project.
         * @param name The task's name.
         * @param shortName Its short spelling, or {@code null}.
         * @return The container's name.
         */
        String container(String project, String name, @Nullable String shortName);
    }

    /**
     * What a task's record says it was made with.
     *
     * @param parent The task that started it, or {@code null} when the person did.
     * @param agent Its agent, or {@code null}.
     * @param model Its model, or {@code null}.
     */
    public record Made(@Nullable String parent, @Nullable String agent, @Nullable String model) {}

    /** What the start's launch settles of the request, read where the launch reads it. */
    public interface Launch {

        /**
         * Returns the parts and place the start takes, checked against Porelo's own start rules.
         *
         * @param asked What the start asks.
         * @return They.
         */
        StartParts taken(StartRequest asked);

        /**
         * Returns the name the start's launch takes and, for an unnamed start, the choice made.
         *
         * @param asked What the start asks.
         * @return It.
         */
        Naming naming(StartRequest asked);
    }

    /**
     * The name a start's launch takes.
     *
     * @param task The task's name as the launch names it.
     * @param shortName Its short spelling, or {@code null}.
     * @param first The name chosen for an unnamed start, or {@code null}.
     */
    public record Naming(
            String task, @Nullable String shortName, TaskNames.@Nullable Chosen first) {}

    /** The admission's answer: a reservation or a refusal. */
    public sealed interface Answer permits Admitted, Refused {}

    /**
     * The start may run, as the request says, while it holds its reservation.
     *
     * @param request What the start is called with: its name and its agent settled.
     * @param told What the start is told beside it: the note about its name, and whether Porelo
     *     chose that.
     * @param reservation Its place among the caller's children, released once it ends.
     */
    public record Admitted(StartRequest request, StartTold told, Reservation reservation)
            implements Answer {}

    /**
     * The start may not run.
     *
     * @param refusal Why.
     */
    public record Refused(ChildStartRefusal refusal) implements Answer {}

    /** One start's place among those starting; released once, by its last reply or its end. */
    public final class Reservation {

        private Reservation() {}

        /** Frees the place; a second call does nothing. */
        public void release() {
            synchronized (starting) {
                starting.remove(this);
            }
        }
    }

    /** One start running now: who asked for it, and the container it is making or bringing back. */
    private record Starting(String caller, String container) {}

    /** A refusal found deep in the checks, turned into the answer at the top. */
    private static final class Denied extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private final transient ChildStartRefusal refusal;

        Denied(final ChildStartRefusal refusal) {
            super(null, null, false, false);
            this.refusal = refusal;
        }
    }

    private final Records records;

    /** The starts running now, one entry per reservation. Guarded by itself. */
    private final Map<Reservation, Starting> starting = new HashMap<>();

    /**
     * Constructor over the machine's task records.
     *
     * @param records What the admission reads of them.
     */
    public ChildStartAdmission(final Records records) {
        this.records = records;
    }

    /**
     * Answers whether a task may make this call at all, judged before the call is read: the caller
     * is a task of the project, and the call carries only parameters a task's start may set, a
     * parameter sent as {@code null} among them.
     *
     * @param caller The task asking, as its socket establishes it.
     * @param carried The parameters the call carried, by name.
     * @return The refusal, or {@code null} when the call is read and judged on.
     */
    public @Nullable Refused screened(final Caller.Task caller, final Set<String> carried) {
        try {
            screen(caller, carried);
            return null;
        } catch (Denied denied) {
            return new Refused(denied.refusal);
        }
    }

    /**
     * Answers whether a task may start what it asks, and reserves its place when it may.
     *
     * @param caller The task asking, as its socket establishes it.
     * @param carried The parameters the call carried, by name.
     * @param asked What the call asks, read.
     * @param endpoint What the project's file allows now.
     * @param launch What the launch settles of the request.
     * @return The reservation and the request to start with, or the refusal.
     * @throws IOException When the reservations of names cannot be read.
     * @throws org.fuin.porelo.app.base.BadRequest Naming a field the start judges malformed.
     */
    public Answer admit(
            final Caller.Task caller,
            final Set<String> carried,
            final StartRequest asked,
            final McpEndpoint endpoint,
            final Launch launch)
            throws IOException {
        try {
            return checked(caller, carried, asked, endpoint, launch);
        } catch (Denied denied) {
            return new Refused(denied.refusal);
        }
    }

    private Admitted checked(
            final Caller.Task task,
            final Set<String> carried,
            final StartRequest asked,
            final McpEndpoint endpoint,
            final Launch launch)
            throws IOException {
        final String caller = task.task();
        final String project = task.project();
        screen(task, carried);
        // A malformed member before any other refusal.
        final StartAsked start = StartAsked.of(asked);
        final TaskParts parent = records.parts(caller);
        if (parent == null || !parent.holds(Right.START)) {
            throw new Denied(new ChildStartRefusal.NoRightToStart());
        }
        // Before any other task's name is looked up: a start asking more is refused alike whether
        // or not a task of that name exists.
        final StartParts taken = withParentsGrant(launch.taken(asked), parent, endpoint);
        refuseBeyond(taken.parts(), parent);
        refuseProjectModeAndPrompt(project, asked);
        refuseMinutes(asked, start, endpoint);
        // Chosen once, here: the name the request carries, the one moved on below and the note a
        // task is told are one value.
        final Naming naming = launch.naming(asked);
        synchronized (starting) {
            return reserve(caller, project, endpoint, asked, naming, parent, taken);
        }
    }

    /** Refuses a caller that is no task of the project, then a parameter no task may set. */
    private void screen(final Caller.Task task, final Set<String> carried) {
        if (!(records.lookup(task.task(), task.project()) instanceof TaskIdentities.Found)) {
            throw new Denied(new ChildStartRefusal.NotItsOwn(task.task(), ""));
        }
        for (final String parameter : new TreeSet<>(carried)) {
            if (!PARAMETERS.contains(parameter)) {
                throw new Denied(new ChildStartRefusal.ParameterNotAllowed(parameter));
            }
        }
    }

    /**
     * A start that names no grant takes its parent's rather than all the file releases, so a task
     * need not know its own; another task's work takes none. What the file has stopped releasing
     * since the parent's start is left out, or every such child would be refused.
     */
    private static StartParts withParentsGrant(
            final StartParts taken, final TaskParts parent, final McpEndpoint endpoint) {
        if (taken.asked().grants() != null || taken.parts().readsAnothersWork()) {
            return taken;
        }
        final Map<String, ToolRelease> grants = new LinkedHashMap<>();
        parent.grants()
                .forEach(
                        (service, grant) -> {
                            final ToolRelease still =
                                    grant.within(
                                            endpoint.releases()
                                                    .getOrDefault(service, ToolRelease.NOTHING));
                            if (!ToolRelease.NOTHING.equals(still)) {
                                grants.put(service, still);
                            }
                        });
        return taken.granted(grants);
    }

    /**
     * The grants as a start names them, so the launch takes these and not all the file releases.
     */
    private static List<ToolGrant> named(final Map<String, ToolRelease> grants) {
        return grants.entrySet().stream()
                .map(
                        each -> {
                            final Map<String, Object> members =
                                    new LinkedHashMap<>(each.getValue().document());
                            members.put("service", each.getKey());
                            return ToolGrant.read(members).orThrow();
                        })
                .toList();
    }

    /** Refuses a child's parts that exceed its parent's or break one of Porelo's start rules. */
    private static void refuseBeyond(final TaskParts child, final TaskParts parent) {
        // Credentials and clearance are refused by name before: a task's start names neither.
        final Optional<TaskParts.Broken> broken =
                child.exceeds(parent).or(() -> StartRules.broken(child, false, null, false));
        if (broken.isPresent()) {
            throw new Denied(
                    new ChildStartRefusal.RuleBroken(broken.get().rule(), broken.get().detail()));
        }
    }

    /** The project, the mode and the prompt a task's start may carry. */
    private static void refuseProjectModeAndPrompt(final String project, final StartRequest asked) {
        final String named = StartNames.text(asked.project());
        if (!project.equals(named)) {
            throw new Denied(new ChildStartRefusal.ProjectNotItsOwn(named, project));
        }
        final Mode mode = asked.mode();
        if (mode != null && mode != Mode.UNATTENDED) {
            throw new Denied(new ChildStartRefusal.UnattendedOnly(mode.text()));
        }
        final @Nullable String prompt = asked.prompt();
        if (prompt == null || prompt.isBlank()) {
            // Without one the container stays up with no run to end it.
            throw new Denied(new ChildStartRefusal.PromptRequired());
        }
    }

    /** The minutes a start asks for, within what the endpoint allows. */
    private static void refuseMinutes(
            final StartRequest asked, final StartAsked start, final McpEndpoint endpoint) {
        // Read as the daemon's own Start reads it, so both refuse the same values; a whole number
        // below one is this endpoint's own, shorter refusal.
        final Long sent = asked.minutes();
        final int minutes =
                sent != null && sent < 1 && sent >= Integer.MIN_VALUE
                        ? sent.intValue()
                        : start.minutesAsked();
        if (minutes < 1) {
            // Over before it began, the run would leave its container up.
            throw new Denied(new ChildStartRefusal.RunTooShort(minutes));
        }
        if (minutes > endpoint.minutes()) {
            throw new Denied(new ChildStartRefusal.RunTooLong(minutes, endpoint.minutes()));
        }
    }

    /** The task a start is made for: its name, its container and the note about its name. */
    private record Place(boolean found, String name, String container, @Nullable String said) {}

    /**
     * Settles the name, the container and the agent of one start, and counts it as the caller's;
     * called holding the lock on the starts.
     */
    private Admitted reserve(
            final String caller,
            final String project,
            final McpEndpoint endpoint,
            final StartRequest asked,
            final Naming naming,
            final TaskParts parent,
            final StartParts taken)
            throws IOException {
        final boolean unnamed = StartNames.named(asked).isEmpty();
        // As the launch names it: a task given by its container name is the same task.
        final TaskIdentities.Result selected = records.lookup(naming.task(), project);
        if (selected instanceof TaskIdentities.Refused refused
                && refused.reason() != TaskIdentities.Reason.MISSING) {
            throw new Denied(new ChildStartRefusal.NotItsOwn(naming.task(), ""));
        }
        if (selected instanceof TaskIdentities.Refused && ContainerName.isPorelo(naming.task())) {
            throw new Denied(new ChildStartRefusal.NotItsOwn(naming.task(), ""));
        }
        final Place place = placeOf(project, naming, selected, unnamed);
        if (beingStarted(place.container())) {
            throw new Denied(new ChildStartRefusal.AlreadyStarting(place.container()));
        }
        // The name settled once: the start would otherwise pick an unnamed task's again, and
        // another than the one counted here once a task of that name exists.
        final StartRequest named =
                asked.toBuilder()
                        .task(!unnamed && place.found() ? place.container() : place.name())
                        .build();
        final String said = place.said();
        final StartRequest made =
                madeWith(caller, endpoint, asked, named, selected, place, parent, taken);
        final Reservation reservation = countAndReserve(caller, endpoint, place.container());
        return new Admitted(made, new StartTold(said, unnamed), reservation);
    }

    private Place placeOf(
            final String project,
            final Naming naming,
            final TaskIdentities.Result selected,
            final boolean unnamed)
            throws IOException {
        final String picked =
                selected instanceof TaskIdentities.Found found
                        ? found.identity().task()
                        : naming.task();
        String name = picked;
        int at = 1;
        TaskNames.Chosen chosen =
                naming.first() != null ? naming.first() : TaskNames.Chosen.free(picked);
        // Unnamed, past the name another start picked and has not made yet.
        while (unnamed) {
            final String holder = heldBy(project, name, naming.shortName());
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
                        : records.container(project, name, naming.shortName());
        return new Place(selected instanceof TaskIdentities.Found, name, container, said);
    }

    /**
     * Says what holds an unnamed start's name, under the starts' lock: {@code the task <name>},
     * {@code a start reserving it}, or {@code null} when the name is free.
     */
    private @Nullable String heldBy(
            final String project, final String name, final @Nullable String shortName)
            throws IOException {
        if (beingStarted(records.container(project, name, shortName))
                || records.reserved(project, name)) {
            return "a start reserving it";
        }
        return records.lookup(name, project) instanceof TaskIdentities.Refused refusal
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

    /** The agent and model a start runs with, those a task brought back was made with. */
    private StartRequest madeWith(
            final String caller,
            final McpEndpoint endpoint,
            final StartRequest asked,
            final StartRequest named,
            final TaskIdentities.Result selected,
            final Place place,
            final TaskParts parent,
            final StartParts taken) {
        final String agent = StartNames.text(asked.agent());
        final String model = StartNames.text(asked.model());
        String runs = agent;
        @Nullable String asks = model.isEmpty() ? null : model;
        final Made existing = records.made(place.container());
        if (existing != null) {
            final @Nullable String parentOf = existing.parent();
            final @Nullable String agentOf = existing.agent();
            final @Nullable String modelOf = existing.model();
            final String recordedParent = parentOf == null ? "" : parentOf;
            if (!(selected instanceof TaskIdentities.Found)) {
                throw new Denied(
                        new ChildStartRefusal.NotItsOwn(place.container(), recordedParent));
            }
            if (!caller.equals(parentOf)) {
                // Bringing back a task it did not start would run its prompt in another's work.
                throw new Denied(
                        new ChildStartRefusal.NotItsOwn(place.container(), recordedParent));
            }
            refuseBroughtBack(place.container(), parent, taken);
            final String made = agentOf == null ? "" : agentOf;
            if (!agent.isEmpty() && !agent.equals(made)
                    || !model.isEmpty() && !model.equals(modelOf)) {
                throw new Denied(
                        new ChildStartRefusal.MadeWithAnother(
                                place.container(), made, modelOf == null ? "" : modelOf));
            }
            runs = made;
            asks = modelOf;
        }
        if (runs.isEmpty() || !endpoint.allows(runs, asks)) {
            throw new Denied(
                    new ChildStartRefusal.AgentNotAllowed(
                            runs, asks == null ? "" : asks, endpoint.allowed()));
        }
        final StartRequest.Builder settled = named.toBuilder().agent(runs);
        if (existing == null && asked.toolGrants() == null && !taken.parts().readsAnothersWork()) {
            settled.toolGrants(named(taken.parts().grants()));
        }
        return asks == null ? settled.build() : settled.model(asks).build();
    }

    /** Brought back with the parts it recorded, which stay within its parent's. */
    private void refuseBroughtBack(
            final String container, final TaskParts parent, final StartParts taken) {
        final TaskParts kept = records.parts(container);
        if (kept == null) {
            throw new Denied(
                    new ChildStartRefusal.RuleBroken(
                            TaskParts.EXCEEDS_PARENT, "no recorded parts that read"));
        }
        // A member the start names must be the recorded one; one it leaves out keeps it.
        if (taken.asked().changes(kept)) {
            throw new Denied(new ChildStartRefusal.RightsChanged());
        }
        refuseBeyond(kept, parent);
    }

    /**
     * Counts each start running once, and a running child once unless a start holds it, and takes
     * the place when the limit has room; under the starts' lock, so the count and the place are one
     * step.
     */
    private Reservation countAndReserve(
            final String caller, final McpEndpoint endpoint, final String container) {
        int running = 0;
        final Set<String> counted = new HashSet<>();
        for (final Starting other : starting.values()) {
            if (other.caller().equals(caller)) {
                running++;
                counted.add(other.container());
            }
        }
        for (final String child : records.runningChildren(caller)) {
            if (!counted.contains(child) && !child.equals(container)) {
                running++;
            }
        }
        if (running + 1 > endpoint.tasks()) {
            throw new Denied(
                    new ChildStartRefusal.ChildLimitReached(caller, running, endpoint.tasks()));
        }
        final Reservation taken = new Reservation();
        starting.put(taken, new Starting(caller, container));
        return taken;
    }
}
