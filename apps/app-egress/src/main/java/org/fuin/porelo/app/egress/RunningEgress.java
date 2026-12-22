package org.fuin.porelo.app.egress;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.DefaultProject;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.shield.DnsPolicy;
import org.fuin.porelo.wire.GrantedNames;
import org.jspecify.annotations.Nullable;

/**
 * Widening what a task that is already running may reach.
 *
 * <p>The alternative today is to stop the run and start another one, which throws away a workspace,
 * a gate token, commits that never reached the gate and an agent halfway through something - to add
 * one line to a file. This does it in place.
 *
 * <p><strong>Two halves, because dnsmasq only gives one of them.</strong> A name has to resolve and
 * its addresses have to be let through. The resolver is told by appending to its servers file and
 * signaling it - the one part dnsmasq re-reads, measured - and the firewall is not told at all: the
 * name is recorded as granted to this run, the first connection is still dropped, and the clearance
 * watcher recognizes it and allows it without asking anybody. That costs one packet and a retry,
 * which is what every clearance decision costs.
 */
public final class RunningEgress {

    /** How far a change goes. Stated by the caller, never defaulted. */
    public enum Scope {

        /** This run only. The project file is untouched, and the next task will ask again. */
        RUN,

        /**
         * This run, and the section a person writes into the project file so the next task starts
         * with it; Porelo changes no project file itself.
         */
        RUN_AND_PROJECT;

        /**
         * Reads the scope a caller said, by its name in any case.
         *
         * @param said The scope as the call carried it.
         * @return The scope.
         * @throws ScopeMissing For "": a scope is never chosen for a caller.
         * @throws BadRequest Naming {@code scope} for a text that names no scope.
         */
        public static Scope said(final String said) {
            if (said.isEmpty()) {
                throw new ScopeMissing();
            }
            for (final Scope scope : values()) {
                if (scope.name().equalsIgnoreCase(said)) {
                    return scope;
                }
            }
            throw new BadRequest("scope");
        }
    }

    /** What became of a widening. */
    public enum Outcome {

        /**
         * Applied to the running task; with {@link Scope#RUN_AND_PROJECT}, {@code detail} says what
         * a person writes into the project file.
         */
        WIDENED,

        /**
         * Taken back from the running task; with {@link Scope#RUN_AND_PROJECT}, {@code detail} says
         * what a person writes into the project file.
         */
        NARROWED,

        /** What it would do, having changed nothing. */
        PREVIEWED,

        /** Every name was already granted to this run - or, when narrowing, none of them was. */
        NO_CHANGE,

        /** No such task, or it is not up. Nothing can be changed in a container that is gone. */
        NOT_RUNNING,

        /** The project is offline, so its tasks reach nothing and this is not a way around that. */
        REFUSED_BY_CLASS,

        /**
         * A name asked for is refused for this task, and a widening does not take a refusal back.
         */
        REFUSED_NAME,

        /**
         * The run was changed, and no section for the project file can be said: nothing knows where
         * it is, or the change would not read there.
         */
        NO_PROJECT_FILE,

        /** The run could not be widened. {@code detail} says why. */
        FAILED
    }

    /**
     * What a widening did.
     *
     * @param outcome What became of it.
     * @param opens Names it grants, in the order they were asked for.
     * @param persisted Whether the project file was changed as well; never, as Porelo changes no
     *     project file.
     * @param detail Why it was refused or what went wrong, or what a person writes into the project
     *     file; {@code null} when there is nothing to say.
     * @param file The project file a person writes into, or {@code null}.
     */
    public record Effect(
            Outcome outcome,
            List<String> opens,
            boolean persisted,
            @Nullable String detail,
            @Nullable String file) {

        /**
         * Constructor with defensive copies.
         *
         * @param outcome What became of it.
         * @param opens Names it grants.
         * @param persisted Whether the project file was changed too.
         * @param detail Why, or {@code null}.
         */
        public Effect {
            opens = List.copyOf(opens);
        }

        /**
         * Constructor for a widening that wrote no project file.
         *
         * @param outcome What became of it.
         * @param opens Names it grants.
         * @param persisted Whether the project file was changed too.
         * @param detail Why, or {@code null}.
         */
        public Effect(
                Outcome outcome, List<String> opens, boolean persisted, @Nullable String detail) {
            this(outcome, opens, persisted, detail, null);
        }

        static Effect refused(Outcome outcome, String detail) {
            return new Effect(outcome, List.of(), false, detail);
        }
    }

    /** Dot-separated labels of letters, digits, '-' and '_', the shape the resolver is given. */
    private static final java.util.regex.Pattern HOST_NAME =
            java.util.regex.Pattern.compile(
                    "[A-Za-z0-9_](?:[A-Za-z0-9_-]{0,61}[A-Za-z0-9_])?"
                            + "(?:\\.[A-Za-z0-9_](?:[A-Za-z0-9_-]{0,61}[A-Za-z0-9_])?)*\\.?");

    private final PoreloContext context;

    /** The task's block, which a withdrawal narrows. */
    private final org.fuin.porelo.shield.EgressEnforcement enforcement;

    /** The clock a wait for a restart is measured by. */
    private final java.util.function.LongSupplier nanos;

    /**
     * How long a withdrawal waits for a restart of its task, under the {@code machines} factor,
     * before it is refused.
     *
     * <p>A restart's own longest wait is a helper's, {@code GateWiring.HELPER_PATIENCE} of 20
     * seconds, so a restart of a task with helpers routinely runs for seconds and may run for that
     * long. The daemon's caller of a withdrawal waits for its one answer at most the varlink
     * client's default deadline of 30 seconds: 20 seconds here leave the withdrawal's own firewall
     * calls and its saving 10 seconds within it, so a refusal reaches that caller instead of its
     * timeout.
     */
    static final java.time.Duration RESTART_WAIT = java.time.Duration.ofSeconds(20);

    /** How long a wait for a restart runs before it is said, as the watcher's wait is said. */
    static final java.time.Duration SLOW_RESTART = java.time.Duration.ofSeconds(3);

    /**
     * Constructor with the context to act through.
     *
     * @param context Where the paths, the runtime and the project registry come from.
     */
    public RunningEgress(PoreloContext context) {
        this(context, context.enforcement());
    }

    /**
     * Constructor with the enforcement a withdrawal acts through.
     *
     * @param context The context to act through.
     * @param enforcement The task's block.
     */
    RunningEgress(PoreloContext context, org.fuin.porelo.shield.EgressEnforcement enforcement) {
        this(context, enforcement, System::nanoTime);
    }

    /**
     * Constructor with the enforcement a withdrawal acts through and the clock its waits are
     * measured by.
     *
     * @param context The context to act through.
     * @param enforcement The task's block.
     * @param nanos The clock, in nanoseconds, as {@link System#nanoTime} counts them.
     */
    RunningEgress(
            PoreloContext context,
            org.fuin.porelo.shield.EgressEnforcement enforcement,
            java.util.function.LongSupplier nanos) {
        this.context = context;
        this.enforcement = enforcement;
        this.nanos = nanos;
    }

    /**
     * Grants names to a running task, and optionally says what to write into its project file.
     *
     * @param given The task, by the name 'porelo task list' shows or by its container's.
     * @param names Host names to grant.
     * @param scope How far the change goes.
     * @param dryRun Whether to stop before changing anything.
     * @return What it did, or why it did nothing.
     */
    public Effect widen(String given, List<String> names, Scope scope, boolean dryRun) {

        // By the name 'porelo task list' shows or by its container's, as every task command takes
        // a task; a name no task has stays as given, and is refused below as no running task.
        final String container = TaskTarget.spelled(context, given);

        final TaskInventory.Task task =
                new TaskInventory(context)
                        .tasks().stream()
                                .filter(candidate -> candidate.name().equals(container))
                                .findFirst()
                                .orElse(null);
        if (task == null || !task.running()) {
            return Effect.refused(Outcome.NOT_RUNNING, "no running task called " + given);
        }
        if (DefaultProject.is(task.project())) {
            return Effect.refused(Outcome.REFUSED_BY_CLASS, EgressControl.DEFAULT_REFUSED);
        }
        if (SecurityClass.OFFLINE.name().equalsIgnoreCase(String.valueOf(task.securityClass()))) {
            // The class is the project's promise that its tasks reach nothing. A run that could
            // step around it would make the promise worth nothing, and the way out already exists:
            // raise the class in the project file and start a task.
            return Effect.refused(
                    Outcome.REFUSED_BY_CLASS,
                    "project '"
                            + task.project()
                            + "' is offline, so its tasks reach nothing."
                            + " Raise the security class in the project file and start a task.");
        }

        final Path state = context.paths().tasks().containerState(container);
        // Refused rather than done: the resolver answers a refused name NXDOMAIN whatever the
        // servers file allows - measured, a widening appended and signalled changed nothing - so
        // reporting it as opened would be a success that is not one.
        for (final String name : names) {
            if (!name.isBlank() && !HOST_NAME.matcher(name.strip()).matches()) {
                // Written into the resolver's servers file as it came, a '/' or a '#' names other
                // domains there - '#' is every one - and a line break writes a line of its own.
                return Effect.refused(
                        Outcome.REFUSED_NAME,
                        "'" + name.strip() + "' is not a host name, so nothing was widened");
            }
        }
        final java.util.Set<String> refused = refusedBy(state);
        for (final String name : names) {
            final String covering = covering(refused, name.strip());
            if (covering != null) {
                return Effect.refused(
                        Outcome.REFUSED_NAME,
                        name.strip()
                                + " is refused for this task"
                                + (covering.equals(name.strip()) ? "" : ", under " + covering)
                                + " - by its agent, its project or its repository, and a widening"
                                + " does not take that back");
            }
        }
        try {
            if (dryRun) {
                return widen(task, container, state, names, scope, true);
            }
            return FileLocks.holdingInside(
                    state.resolve(GrantedNames.LOCK),
                    () -> widen(task, container, state, names, scope, false));
        } catch (IOException ex) {
            return Effect.refused(
                    Outcome.FAILED, "cannot widen " + container + ": " + ex.getMessage());
        }
    }

    /** Checks, resolves and adds grants under the task's grant lock, superseding withdrawals. */
    private Effect widen(
            TaskInventory.Task task,
            String container,
            Path state,
            List<String> names,
            Scope scope,
            boolean dryRun)
            throws IOException {
        final List<String> wanted = new ArrayList<>();
        names.stream()
                .map(String::strip)
                .filter(name -> !name.isEmpty())
                .filter(name -> !GrantedNames.covers(state, name))
                .forEach(
                        name -> {
                            if (!wanted.contains(name)) {
                                wanted.add(name);
                            }
                        });
        if (wanted.isEmpty()) {
            if (!dryRun) {
                for (final String name : names) {
                    GrantedNames.supersede(state, name.strip());
                }
                new TaskState(context).save(container);
            }
            return new Effect(Outcome.NO_CHANGE, List.of(), false, null);
        }
        if (dryRun) {
            return new Effect(Outcome.PREVIEWED, wanted, false, null);
        }

        try {
            resolve(state, wanted);
            for (final String name : wanted) {
                GrantedNames.add(state, name);
            }
            for (final String name : names) {
                GrantedNames.supersede(state, name.strip());
            }
            // Kept across a reboot as it is across a stop: the grant is the run's until the task
            // goes.
            new TaskState(context).save(container);
        } catch (IOException ex) {
            return Effect.refused(
                    Outcome.FAILED, "cannot widen " + container + ": " + ex.getMessage());
        }

        if (scope == Scope.RUN) {
            return new Effect(Outcome.WIDENED, wanted, false, null);
        }
        return persist(task, wanted);
    }

    /**
     * What a withdrawal did.
     *
     * @param outcome What became of it.
     * @param closes Names it takes back, in the order they were asked for.
     * @param addresses How many addresses were removed from the firewall.
     * @param persisted Whether the project file was changed as well; never, as Porelo changes no
     *     project file.
     * @param detail Why it was refused or what went wrong, or what a person writes into the project
     *     file; {@code null} when there is nothing to say.
     * @param file The project file a person writes into, or {@code null}.
     */
    public record Withdrawal(
            Outcome outcome,
            List<String> closes,
            int addresses,
            boolean persisted,
            @Nullable String detail,
            @Nullable String file) {

        /**
         * Constructor with defensive copies.
         *
         * @param outcome What became of it.
         * @param closes Names it takes back.
         * @param addresses Addresses removed.
         * @param persisted Whether the project file was changed too.
         * @param detail Why, or {@code null}.
         */
        public Withdrawal {
            closes = List.copyOf(closes);
        }

        /**
         * Constructor for a withdrawal that wrote no project file.
         *
         * @param outcome What became of it.
         * @param closes Names it takes back.
         * @param addresses Addresses removed.
         * @param persisted Whether the project file was changed too.
         * @param detail Why, or {@code null}.
         */
        public Withdrawal(
                Outcome outcome,
                List<String> closes,
                int addresses,
                boolean persisted,
                @Nullable String detail) {
            this(outcome, closes, addresses, persisted, detail, null);
        }

        static Withdrawal refused(Outcome outcome, String detail) {
            return new Withdrawal(outcome, List.of(), 0, false, detail);
        }
    }

    /**
     * Takes names back from a running task.
     *
     * <p><strong>This stops new connections and not the ones already running.</strong> The name
     * stops resolving and its recorded addresses come out of the firewall, so nothing new can be
     * reached - but the ruleset accepts {@code ct state established,related} without consulting the
     * set again, so a transfer in progress runs to its end. Anything reporting this has to say so:
     * "narrowed" on its own would claim the host is unreachable, and it is not, yet.
     *
     * <p>The addresses come from what was recorded when each grant was applied, never from
     * resolving the name again here. Re-resolving was rejected for a measured reason: a CDN, GeoDNS
     * or plain round-robin answers Porelo and the container differently, and the addresses that
     * differ are exactly the ones a withdrawal would leave open. They are those of every name the
     * grant covers, its subdomains among them, as the watcher let them through under it - except a
     * subdomain granted on its own that stays granted, and an address also recorded under a name a
     * remaining grant covers.
     *
     * <p>Under the task's grant lock from reading the grants to saving the task's state, which the
     * watcher's every allow takes too: an allow of the name lands wholly before the withdrawal,
     * which then takes it out, or wholly after it, which then finds the withdrawal and applies
     * nothing.
     *
     * <p>Under the task's resume lock around it, taken first: a resume of the task, which starts it
     * again and may stop it again, lands wholly before the withdrawal or wholly after it, so the
     * withdrawal acts on one run only. Whether the task runs is read again under both locks, and
     * its block is rebuilt by the mark of the run read there, never by the container's name again.
     * The wait for a restart has a bound, {@link #RESTART_WAIT}: past it the withdrawal is refused
     * with nothing withdrawn, and a wait longer than {@link #SLOW_RESTART} is said once where a
     * caller gives a channel for it. The wait for the grant lock has none, and is not said.
     *
     * @param given The task, by the name 'porelo task list' shows or by its container's.
     * @param names Names to take back.
     * @param scope This run, or this run and the project file.
     * @param dryRun Whether to report rather than apply.
     * @return What happened.
     */
    public Withdrawal narrow(String given, List<String> names, Scope scope, boolean dryRun) {
        return narrow(given, names, scope, dryRun, null);
    }

    /**
     * Takes names back from a running task, saying a long wait for a restart of it.
     *
     * @param given The task, by the name 'porelo task list' shows or by its container's.
     * @param names Names to take back.
     * @param scope This run, or this run and the project file.
     * @param dryRun Whether to report rather than apply.
     * @param said Where a long wait for a restart of the task is said, or {@code null} for nowhere.
     * @return What happened.
     */
    public Withdrawal narrow(
            String given,
            List<String> names,
            Scope scope,
            boolean dryRun,
            @Nullable PrintWriter said) {

        // By the name 'porelo task list' shows or by its container's, as every task command takes
        // a task; a name no task has stays as given, and is refused below as no running task.
        final String container = TaskTarget.spelled(context, given);

        // A fast refusal only: whether it runs is read again under the locks.
        final TaskInventory.Task task = running(container);
        if (task == null) {
            return Withdrawal.refused(Outcome.NOT_RUNNING, "no running task called " + given);
        }

        // No class refusal here, and deliberately: an offline project has granted nothing, so this
        // answers NO_CHANGE by itself. Taking a grant away can never widen anything, which is the
        // only thing a class exists to prevent.
        // Its block is changed by entering its network through the runtime's processes: a runtime
        // without them refuses before the grants lock is made, a dry run too, since what it would
        // preview could not be applied.
        if (context.processes().isEmpty()) {
            return Withdrawal.refused(
                    Outcome.FAILED,
                    "cannot narrow "
                            + container
                            + ": "
                            + org.fuin.porelo.app.base.RuntimeRole.PROCESSES.refusal(
                                    "taking a name back from a running task"));
        }
        final Path state = context.paths().tasks().containerState(container);
        try {
            if (dryRun) {
                return narrow(task, container, state, names, scope, null);
            }
            if (!Files.isDirectory(state)) {
                // Before the resume's lock, which lies beside the state directory and would be
                // made for a task whose state is gone and left behind.
                return Withdrawal.refused(Outcome.NOT_RUNNING, stateMissing(given));
            }
            // The resume's lock first, then the grant lock, as everywhere both are held. No holder
            // of the grant lock may take the resume lock: the watcher takes only the grant lock.
            // The grant lock inside the state directory only: a task removed meanwhile is not made
            // again by it. The wait for a restart has a bound, the wait for the grant lock none.
            final long waiting = nanos.getAsLong();
            final java.util.Optional<Withdrawal> held =
                    FileLocks.holdingWithin(
                            TaskLifecycle.resumeLock(state, container),
                            context.limits().machines(RESTART_WAIT),
                            context.limits(),
                            () -> {
                                sayWait(waiting, said);
                                return FileLocks.holdingInside(
                                        state.resolve(GrantedNames.LOCK),
                                        () -> narrowHeld(given, container, state, names, scope));
                            });
            if (held.isEmpty()) {
                // Nothing was read or withdrawn: the restart decides what runs, and asking again
                // after it narrows that run.
                return Withdrawal.refused(
                        Outcome.FAILED, "a restart of " + given + " is running, try again");
            }
            return held.get();
        } catch (java.nio.file.NoSuchFileException ex) {
            // Its state directory went while this waited, as with a removal: nothing is left here
            // to narrow.
            return Withdrawal.refused(Outcome.NOT_RUNNING, stateMissing(given));
        } catch (IOException ex) {
            return Withdrawal.refused(
                    Outcome.FAILED, "cannot narrow " + container + ": " + ex.getMessage());
        }
    }

    /**
     * Says once a wait for a restart that took longer than {@link #SLOW_RESTART}, where the caller
     * gives a channel for it.
     *
     * @param waiting When the wait began, by {@link #nanos}.
     * @param said Where it is said, or {@code null} for nowhere.
     */
    private void sayWait(long waiting, @Nullable PrintWriter said) {
        final java.time.Duration waited = java.time.Duration.ofNanos(nanos.getAsLong() - waiting);
        if (said != null && waited.compareTo(SLOW_RESTART) > 0) {
            said.println("porelo: waited " + waited.toSeconds() + " s for the task's restart");
            said.flush();
        }
    }

    /**
     * Says that a task's state is missing, where its container runs but nothing of it is left here
     * to narrow.
     *
     * @param given The task, as it was given.
     * @return The refusal's detail.
     */
    private static String stateMissing(String given) {
        return "the state of " + given + " is missing, so nothing of it can be withdrawn";
    }

    /**
     * Narrows under both locks, from what is read there: a resume that ran while this waited may
     * have stopped the task again, or started another run of it.
     *
     * <p>The task and its run are bound together: its run's mark is read before and after the
     * inventory, and only an equal mark on both sides makes the inventory's task the task of that
     * run. Anything else is another run, and nothing is withdrawn.
     */
    private Withdrawal narrowHeld(
            String given, String container, Path state, List<String> names, Scope scope) {
        final java.util.Optional<RunMark> before;
        final TaskInventory.Task task;
        final java.util.Optional<RunMark> after;
        try {
            before = context.containers().markOf(container);
            task = running(container);
            after = context.containers().markOf(container);
        } catch (RuntimeException ex) {
            return Withdrawal.refused(
                    Outcome.FAILED, "cannot narrow " + container + ": " + ex.getMessage());
        }
        if (task == null || before.isEmpty()) {
            return Withdrawal.refused(Outcome.NOT_RUNNING, "no running task called " + given);
        }
        if (!before.equals(after)) {
            return Withdrawal.refused(
                    Outcome.NOT_RUNNING,
                    "the run of "
                            + given
                            + " changed while it was read; nothing was withdrawn from it");
        }
        return narrow(task, container, state, names, scope, before.get());
    }

    /**
     * Returns the running task of a container, as the inventory lists it now.
     *
     * @param container The task's container.
     * @return The task, or {@code null} when none of that name runs.
     */
    private TaskInventory.@Nullable Task running(String container) {
        return new TaskInventory(context)
                .tasks().stream()
                        .filter(candidate -> candidate.name().equals(container))
                        .filter(TaskInventory.Task::running)
                        .findFirst()
                        .orElse(null);
    }

    /**
     * Reads the grants, withdraws from the firewall, removes the records and saves, all locked; a
     * dry run only reports.
     *
     * @param run The run read under the locks, whose block is narrowed; {@code null} for a dry run.
     */
    private Withdrawal narrow(
            TaskInventory.Task task,
            String container,
            Path state,
            List<String> names,
            Scope scope,
            @Nullable RunMark run) {
        final List<String> granted = GrantedNames.all(state);
        final List<String> wanted = new ArrayList<>();
        names.stream()
                .map(String::strip)
                .filter(name -> !name.isEmpty())
                .filter(granted::contains)
                .forEach(
                        name -> {
                            if (!wanted.contains(name)) {
                                wanted.add(name);
                            }
                        });
        if (wanted.isEmpty()) {
            return new Withdrawal(Outcome.NO_CHANGE, List.of(), 0, false, null);
        }

        // Every name the withdrawn grant covers, its subdomains among them, since the watcher let
        // them through under it - but not a subdomain granted on its own that stays granted, nor
        // an address also recorded under a name a remaining grant covers: both are still granted.
        // Each address once: a parent and its subdomain withdrawn together cover the same records,
        // and the firewall refuses to take out what is not there.
        final List<String> remaining =
                granted.stream().filter(grant -> !wanted.contains(grant)).toList();
        final Set<String> addresses = new LinkedHashSet<>();
        for (final String name : wanted) {
            addresses.addAll(
                    org.fuin.porelo.wire.GrantedAddresses.forCovered(state, name, remaining));
        }
        if (run == null) {
            return new Withdrawal(Outcome.PREVIEWED, wanted, addresses.size(), false, null);
        }

        // Rebuilt before anything changes: a task whose process cannot be found is refused with
        // its records as they were. A container that stopped meanwhile has no block left to narrow.
        // By the mark of the run read under the locks, so a run that ended under the withdrawal
        // is that run's end and never another run of the same name.
        final java.util.Optional<org.fuin.porelo.shield.Enforced> block;
        final java.util.Map<String, List<org.fuin.porelo.shield.Destination>> destinations =
                new java.util.LinkedHashMap<>();
        try {
            block = enforcement.enforced(container, run);
            final Set<String> assigned = new LinkedHashSet<>();
            for (final String name : wanted) {
                destinations.put(
                        name,
                        org.fuin.porelo.wire.GrantedAddresses.forCovered(state, name, remaining)
                                .stream()
                                .filter(assigned::add)
                                .map(org.fuin.porelo.shield.Destination::host)
                                .toList());
            }
        } catch (RuntimeException ex) {
            return Withdrawal.refused(
                    Outcome.FAILED, "cannot narrow " + container + ": " + ex.getMessage());
        }

        // Out of the firewall first, name by name: a name's records go only once each of its
        // addresses is out, so a withdrawal the firewall refused keeps them, and asking again takes
        // them out.
        final List<String> withdrawn = new ArrayList<>();
        String refused = null;
        if (block.isPresent()) {
            for (final var named : destinations.entrySet()) {
                try {
                    for (final org.fuin.porelo.shield.Destination destination : named.getValue()) {
                        block.get().withdraw(destination);
                    }
                    withdrawn.add(named.getKey());
                } catch (RuntimeException ex) {
                    refused = ex.getMessage();
                    break;
                }
            }
            if (refused != null && stopped(container, run)) {
                // Its container stopped under the withdrawal: it reaches nothing any more.
                withdrawn.clear();
                withdrawn.addAll(wanted);
                refused = null;
            }
        } else {
            withdrawn.addAll(wanted);
        }

        try {
            if (!withdrawn.isEmpty()) {
                unresolve(state, withdrawn);
                // A name the firewall refused stays granted, and keeps the records it covers.
                final List<String> stays =
                        granted.stream().filter(grant -> !withdrawn.contains(grant)).toList();
                for (final String name : withdrawn) {
                    GrantedNames.withdraw(state, name);
                    GrantedNames.remove(state, name);
                    org.fuin.porelo.wire.GrantedAddresses.removeCovered(state, name, stays);
                }
                new TaskState(context).save(container);
            }
        } catch (IOException ex) {
            return Withdrawal.refused(
                    Outcome.FAILED, "cannot narrow " + container + ": " + ex.getMessage());
        }

        if (refused != null) {
            // An address the firewall still holds stays reachable: said, and never reported as
            // narrowed.
            final List<String> kept = new ArrayList<>(wanted);
            kept.removeAll(withdrawn);
            return Withdrawal.refused(
                    Outcome.FAILED,
                    "could not take the addresses of "
                            + String.join(", ", kept)
                            + " out of the firewall of "
                            + container
                            + ": "
                            + refused
                            + " - they stay granted, and withdrawing them again takes them out"
                            + (withdrawn.isEmpty()
                                    ? ""
                                    : "; " + String.join(", ", withdrawn) + " were withdrawn"));
        }

        if (scope == Scope.RUN) {
            return new Withdrawal(Outcome.NARROWED, wanted, addresses.size(), false, null);
        }
        return unpersist(task, wanted, addresses.size());
    }

    /**
     * Tells whether one run of a task no longer goes on, as its enforcement answers it: another run
     * of the same name is never taken for it.
     *
     * @param container The task's container.
     * @param run The mark of the run.
     * @return {@code true} when it ended; {@code false} when it goes on or that cannot be told.
     */
    private boolean stopped(String container, RunMark run) {
        try {
            return enforcement.enforced(container, run).isEmpty();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Takes the names out of the running task's resolver, without restarting it.
     *
     * <p>The whole servers file is rewritten and the resolver signalled. Appending cannot remove a
     * line, and a line still in the file is a name dnsmasq still answers.
     *
     * @param state The task's state directory.
     * @param names Names to remove.
     * @throws IOException If the file cannot be written.
     */
    private void unresolve(Path state, List<String> names) throws IOException {

        final Path servers = state.resolve(DnsPolicy.SERVERS_FILE);
        if (!Files.isRegularFile(servers)) {
            return;
        }
        final List<String> kept = new ArrayList<>();
        for (final String line : Files.readAllLines(servers, StandardCharsets.UTF_8)) {
            final boolean withdrawn =
                    names.stream()
                            .anyMatch(name -> line.strip().startsWith("server=/" + name + "/"));
            if (!withdrawn && !line.isBlank()) {
                kept.add(line.strip());
            }
        }
        Files.writeString(
                servers,
                kept.isEmpty()
                        ? ""
                        : String.join(System.lineSeparator(), kept) + System.lineSeparator(),
                StandardCharsets.UTF_8);

        signalResolver(state);
    }

    /**
     * Tells the running task's resolver about the names, without restarting it.
     *
     * <p>Appended to the servers file and signaled: that file is the only part dnsmasq re-reads on
     * {@code SIGHUP}, so nothing is restarted and there is no window in which the container
     * resolves nothing. The recorded pid is the resolver's own - {@code nsenter} execs dnsmasq
     * rather than forking it, which is also why the poststop hook can reap it by that pid.
     *
     * @param state The task's state directory.
     * @param names Names to add.
     * @throws IOException If the file cannot be written.
     */
    private void resolve(Path state, List<String> names) throws IOException {

        final Path servers = state.resolve(DnsPolicy.SERVERS_FILE);
        final StringBuilder added = new StringBuilder();
        for (final String name : names) {
            for (final String resolver : upstreams(servers)) {
                added.append("server=/")
                        .append(name)
                        .append('/')
                        .append(resolver)
                        .append(System.lineSeparator());
            }
        }
        Files.writeString(
                servers,
                added.toString(),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);

        signalResolver(state);
    }

    /**
     * Returns the resolvers this task's own configuration already forwards to.
     *
     * <p>Read back from the file rather than worked out again: a task keeps the upstreams it was
     * started with, and the host's may have changed since. Falls back to the host's for a task
     * whose project declared nothing, where there is no line to read.
     *
     * @param servers The task's servers file.
     * @return Resolver addresses.
     */
    private static Set<String> upstreams(Path servers) {
        final Set<String> found = new LinkedHashSet<>();
        try {
            for (final String line : Files.readAllLines(servers, StandardCharsets.UTF_8)) {
                final String[] parts = line.strip().split("/");
                if (line.startsWith("server=/") && parts.length == 3 && !parts[2].isBlank()) {
                    found.add(parts[2].strip());
                }
            }
        } catch (IOException ex) {
            // Falls through to the host's, below.
        }
        return found.isEmpty() ? new LinkedHashSet<>(TaskRunner.hostResolvers()) : found;
    }

    /**
     * Says what a person writes into the project file so the next task does not start with the
     * names; the file itself is not changed.
     *
     * @param task The running task.
     * @param names Names withdrawn from the run.
     * @param addresses How many addresses came out of the firewall.
     * @return What happened.
     */
    private Withdrawal unpersist(TaskInventory.Task task, List<String> names, int addresses) {

        final String project = task.project();
        final String file =
                project == null
                        ? null
                        : new ProjectInventory(context)
                                .projects().stream()
                                        .filter(candidate -> candidate.name().equals(project))
                                        .map(ProjectSummary::file)
                                        .filter(java.util.Objects::nonNull)
                                        .findFirst()
                                        .orElse(null);
        if (file == null) {
            // The run IS narrowed and says so. Calling this a failure would be the lie in the
            // dangerous direction here too, just pointing the other way: somebody would think the
            // host was still open to this task when it is not.
            return new Withdrawal(
                    Outcome.NO_PROJECT_FILE,
                    names,
                    addresses,
                    false,
                    "the run was narrowed; nothing knows where project '"
                            + project
                            + "' keeps its file, so nothing can be said to write into it");
        }
        final EgressControl.Effect written =
                new EgressControl(context)
                        .apply(
                                Path.of(file),
                                // The repository this task works on, so a grant taken back is taken
                                // back where it was given rather than out of every repository of
                                // the project.
                                task.repository(),
                                new EgressControl.Change(List.of(), List.of(), List.of(), names),
                                false);
        if (written.outcome() == EgressControl.Outcome.NO_CHANGE) {
            return new Withdrawal(Outcome.NARROWED, names, addresses, false, null);
        }
        if (written.outcome() != EgressControl.Outcome.BY_HAND) {
            return new Withdrawal(
                    Outcome.NO_PROJECT_FILE,
                    names,
                    addresses,
                    false,
                    "the run was narrowed; no section for the project file can be said: "
                            + written.detail());
        }
        return new Withdrawal(Outcome.NARROWED, names, addresses, false, written.detail(), file);
    }

    /**
     * Says what a person writes into the project file so the next task starts with the names; the
     * file itself is not changed.
     *
     * @param task The running task.
     * @param names Names that were granted.
     * @return What became of it, the run having been widened either way.
     */
    private Effect persist(TaskInventory.Task task, List<String> names) {

        final String project = task.project();
        final String file =
                project == null
                        ? null
                        : new ProjectInventory(context)
                                .projects().stream()
                                        .filter(candidate -> candidate.name().equals(project))
                                        .map(ProjectSummary::file)
                                        .filter(java.util.Objects::nonNull)
                                        .findFirst()
                                        .orElse(null);
        if (file == null) {
            // The run is widened and says so. Reporting this as a failure would be a lie in the
            // more dangerous direction: somebody would think nothing had changed.
            return new Effect(
                    Outcome.NO_PROJECT_FILE,
                    names,
                    false,
                    "the run was widened; nothing knows where project '"
                            + project
                            + "' keeps its file, so nothing can be said to write into it");
        }
        final EgressControl.Effect written =
                new EgressControl(context)
                        .apply(
                                Path.of(file),
                                // Remembered against the repository the task works on. Allowing one
                                // connection must not widen the five other repositories of the same
                                // project.
                                task.repository(),
                                new EgressControl.Change(List.of(), List.of(), names, List.of()),
                                false);
        if (written.outcome() == EgressControl.Outcome.NO_CHANGE) {
            return new Effect(Outcome.WIDENED, names, false, null);
        }
        if (written.outcome() != EgressControl.Outcome.BY_HAND) {
            return new Effect(
                    Outcome.NO_PROJECT_FILE,
                    names,
                    false,
                    "the run was widened; no section for the project file can be said: "
                            + written.detail());
        }
        return new Effect(Outcome.WIDENED, names, false, written.detail(), file);
    }

    /**
     * Tells the task's resolver to read its servers file again.
     *
     * <p>Through the record's verified identity, as a poststop reap is: the pid alone may belong to
     * something else by now, and a signal is not a thing to send to a guess.
     *
     * @param state The task's state directory.
     * @throws IOException If there is no resolver to tell.
     */
    private void signalResolver(Path state) throws IOException {
        final Path pidFile = state.resolve("dnsmasq.pid");
        if (!Files.isRegularFile(pidFile)) {
            throw new IOException("the resolver's pid file is missing, so it cannot be told");
        }
        final long pid =
                org.fuin.porelo.wire.HelperPid.verified(pidFile)
                        .map(ProcessHandle::pid)
                        .orElseThrow(
                                () ->
                                        new IOException(
                                                "the resolver named in "
                                                        + pidFile
                                                        + " is not running any more, so it cannot"
                                                        + " be told"));
        context.runner()
                .runOrFail(
                        org.fuin.porelo.core.process.Command.of(
                                "kill", "-HUP", String.valueOf(pid)));
    }

    /**
     * Reads the names a running task's resolver refuses, from its own configuration.
     *
     * <p>From the file the resolver reads, not worked out again: what is refused here is exactly
     * what the resolver answers NXDOMAIN for.
     *
     * @param state The task's state directory.
     * @return The refused names, empty when the configuration cannot be read.
     */
    static java.util.Set<String> refusedBy(Path state) {
        final java.util.Set<String> refused = new java.util.LinkedHashSet<>();
        try {
            for (final String line :
                    Files.readAllLines(state.resolve("dns.conf"), StandardCharsets.UTF_8)) {
                if (line.startsWith(DnsPolicy.REFUSED_PREFIX)
                        && line.endsWith("/")
                        && !line.equals(DnsPolicy.REFUSED_PREFIX + "#/")) {
                    refused.add(
                            line.substring(DnsPolicy.REFUSED_PREFIX.length(), line.length() - 1));
                }
            }
        } catch (IOException ex) {
            // No configuration, no refusals to find; the widening then fails where it needs the
            // file.
        }
        return refused;
    }

    /**
     * Returns the refused name a host is, or is under.
     *
     * @param refused The refused names.
     * @param host The host asked for.
     * @return The refusal that covers it, or {@code null}.
     */
    static @org.jspecify.annotations.Nullable String covering(
            java.util.Set<String> refused, String host) {
        for (final String name : refused) {
            if (host.equals(name) || host.endsWith("." + name)) {
                return name;
            }
        }
        return null;
    }
}
