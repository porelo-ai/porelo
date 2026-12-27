package org.fuin.porelo.app.egress;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.contracts.daemon.taskcontrol.HelperName;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.wire.GrantedNames;
import org.jspecify.annotations.Nullable;

/**
 * Widening what a task that is already running may reach.
 *
 * <p>The alternative today is to stop the run and start another one, which throws away a workspace,
 * a gate token, commits that never reached the gate and an agent halfway through something - to add
 * one line to a file. This does it in place.
 *
 * <p>The names are recorded in the task's state, where its resolver and proxy read them at each
 * lookup and each connection: a widening holds from the next one on, a withdrawal stops the next
 * one. A connection already running goes on until it ends.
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

    /** Dot-separated labels of letters, digits, '-' and '_', the shape a name is recorded in. */
    private static final java.util.regex.Pattern HOST_NAME =
            java.util.regex.Pattern.compile(
                    "[A-Za-z0-9_](?:[A-Za-z0-9_-]{0,61}[A-Za-z0-9_])?"
                            + "(?:\\.[A-Za-z0-9_](?:[A-Za-z0-9_-]{0,61}[A-Za-z0-9_])?)*\\.?");

    private final PoreloContext context;

    /** The clock a wait for a restart is measured by. */
    private final java.util.function.LongSupplier nanos;

    /**
     * How long a withdrawal waits for a restart of its task, under the {@code machines} factor,
     * before it is refused.
     *
     * <p>A restart of a task with helpers routinely runs for seconds and, on a slow machine, for as
     * long as a helper is waited for, which is longer than this: the withdrawal is refused then and
     * asked for again. The daemon's caller of a withdrawal waits for its one answer at most its
     * client's default deadline of 30 seconds: 20 seconds here leave the withdrawal's own reading
     * and saving 10 seconds within it, so a refusal reaches that caller instead of its timeout.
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
        this(context, System::nanoTime);
    }

    /**
     * Constructor with the clock a withdrawal's waits are measured by.
     *
     * @param context The context to act through.
     * @param nanos The clock, in nanoseconds, as {@link System#nanoTime} counts them.
     */
    RunningEgress(PoreloContext context, java.util.function.LongSupplier nanos) {
        this.context = context;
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
        if (unserved(state)) {
            return Effect.refused(Outcome.FAILED, madeEarlier("widened", given));
        }
        // Refused rather than done: the task's resolver and proxy refuse such a name whatever was
        // granted, so reporting it as opened would be a success that is not one.
        for (final String name : names) {
            if (!name.isBlank() && !HOST_NAME.matcher(name.strip()).matches()) {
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
                                + (covering.equalsIgnoreCase(name.strip())
                                        ? ""
                                        : ", under " + covering)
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

    /** Checks and adds grants under the task's grant lock, superseding withdrawals. */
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
     * @param persisted Whether the project file was changed as well; never, as Porelo changes no
     *     project file.
     * @param detail Why it was refused or what went wrong, or what a person writes into the project
     *     file; {@code null} when there is nothing to say.
     * @param file The project file a person writes into, or {@code null}.
     */
    public record Withdrawal(
            Outcome outcome,
            List<String> closes,
            boolean persisted,
            @Nullable String detail,
            @Nullable String file) {

        /**
         * Constructor with defensive copies.
         *
         * @param outcome What became of it.
         * @param closes Names it takes back.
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
         * @param persisted Whether the project file was changed too.
         * @param detail Why, or {@code null}.
         */
        public Withdrawal(
                Outcome outcome, List<String> closes, boolean persisted, @Nullable String detail) {
            this(outcome, closes, persisted, detail, null);
        }

        static Withdrawal refused(Outcome outcome, String detail) {
            return new Withdrawal(outcome, List.of(), false, detail);
        }
    }

    /**
     * Takes names back from a running task.
     *
     * <p><strong>This stops new connections and not the ones already running.</strong> The task's
     * resolver and proxy read the grants at each lookup and each connection, so nothing new reaches
     * the name; a transfer in progress runs to its end. Anything reporting this has to say so:
     * "narrowed" on its own would claim the host is unreachable, and it is not, yet.
     *
     * <p>Under the task's grant lock from reading the grants to saving the task's state, which a
     * widening takes too.
     *
     * <p>Under the task's resume lock around it, taken first: a resume of the task, which starts it
     * again and may stop it again, lands wholly before the withdrawal or wholly after it, so the
     * withdrawal acts on one run only. Whether the task runs is read again under both locks. The
     * wait for a restart has a bound, {@link #RESTART_WAIT}: past it the withdrawal is refused with
     * nothing withdrawn, and a wait longer than {@link #SLOW_RESTART} is said once where a caller
     * gives a channel for it. The wait for the grant lock has none, and is not said.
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
        final Path state = context.paths().tasks().containerState(container);
        if (unserved(state)) {
            return Withdrawal.refused(Outcome.FAILED, madeEarlier("narrowed", given));
        }
        try {
            if (dryRun) {
                return narrow(task, container, state, names, scope, true);
            }
            if (!Files.isDirectory(state)) {
                // Before the resume's lock, which lies beside the state directory and would be
                // made for a task whose state is gone and left behind.
                return Withdrawal.refused(Outcome.NOT_RUNNING, stateMissing(given));
            }
            // The resume's lock first, then the grant lock, as everywhere both are held. No holder
            // of the grant lock may take the resume lock.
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
        return narrow(task, container, state, names, scope, false);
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

    /** Reads the grants, removes the records and saves, all locked; a dry run only reports. */
    private Withdrawal narrow(
            TaskInventory.Task task,
            String container,
            Path state,
            List<String> names,
            Scope scope,
            boolean dryRun) {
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
            return new Withdrawal(Outcome.NO_CHANGE, List.of(), false, null);
        }

        if (dryRun) {
            return new Withdrawal(Outcome.PREVIEWED, wanted, false, null);
        }

        try {
            for (final String name : wanted) {
                GrantedNames.withdraw(state, name);
                GrantedNames.remove(state, name);
            }
            new TaskState(context).save(container);
        } catch (IOException ex) {
            return Withdrawal.refused(
                    Outcome.FAILED, "cannot narrow " + container + ": " + ex.getMessage());
        }

        if (scope == Scope.RUN) {
            return new Withdrawal(Outcome.NARROWED, wanted, false, null);
        }
        return unpersist(task, wanted);
    }

    /**
     * Says what a person writes into the project file so the next task does not start with the
     * names; the file itself is not changed.
     *
     * @param task The running task.
     * @param names Names withdrawn from the run.
     * @return What happened.
     */
    private Withdrawal unpersist(TaskInventory.Task task, List<String> names) {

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
            return new Withdrawal(Outcome.NARROWED, names, false, null);
        }
        if (written.outcome() != EgressControl.Outcome.BY_HAND) {
            return new Withdrawal(
                    Outcome.NO_PROJECT_FILE,
                    names,
                    false,
                    "the run was narrowed; no section for the project file can be said: "
                            + written.detail());
        }
        return new Withdrawal(Outcome.NARROWED, names, false, written.detail(), file);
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
     * Whether a task's start recorded no resolver and proxy, so that nothing of it reads what is
     * granted or withdrawn; one whose state is gone is not asked here.
     */
    private static boolean unserved(Path state) {
        return Files.isDirectory(state)
                && TaskHelpers.readFrom(state).helpers().stream()
                        .noneMatch(helper -> HelperName.EGRESS.equals(helper.name()));
    }

    private static String madeEarlier(String change, String given) {
        return given
                + " was made by an earlier Porelo and has no resolver and proxy that follow a"
                + " change, so it cannot be "
                + change
                + "; start a new task";
    }

    /**
     * Reads the names a running task's resolver and proxy refuse, from what they were started with.
     *
     * @param state The task's state directory.
     * @return The refused names.
     */
    static java.util.Set<String> refusedBy(Path state) {
        final java.util.Set<String> refused = new java.util.LinkedHashSet<>();
        for (final TaskHelpers.Helper helper : TaskHelpers.readFrom(state).helpers()) {
            final int at = helper.command().indexOf("--refuse");
            if (HelperName.EGRESS.equals(helper.name())
                    && at >= 0
                    && at + 1 < helper.command().size()) {
                refused.addAll(List.of(helper.command().get(at + 1).split(",")));
            }
        }
        return refused;
    }

    /**
     * Returns the refused name a host is, or is under.
     *
     * @param refused The refused names.
     * @param given The host asked for.
     * @return The refusal that covers it, or {@code null}.
     */
    static @org.jspecify.annotations.Nullable String covering(
            java.util.Set<String> refused, String given) {
        // In the form the task's resolver and proxy compare names in.
        final String lower = given.toLowerCase(java.util.Locale.ROOT);
        final String host = lower.endsWith(".") ? lower.substring(0, lower.length() - 1) : lower;
        for (final String name : refused) {
            final String under = name.toLowerCase(java.util.Locale.ROOT);
            if (host.equals(under) || host.endsWith("." + under)) {
                return name;
            }
        }
        return null;
    }
}
