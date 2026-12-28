package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.BackgroundPass;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.UnsentMessages;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.SourceReleases;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSession;
import org.fuin.porelo.app.model.TaskSources;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.PushesUnderWay;
import org.fuin.porelo.gate.review.HoldJournal;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.runtime.container.AgentExit;
import org.fuin.porelo.runtime.container.SessionState;
import org.fuin.porelo.wire.TaskProfile;
import org.fuin.porelo.wire.WhenSettled;
import org.jspecify.annotations.Nullable;

/**
 * Ends each task started to end by itself, once its agent has ended and nothing of it is held or
 * waiting: stopped, and removed when its start asked for that.
 *
 * <p>In the daemon rather than in the start, whose terminal may be closed long before a person
 * decided the task's last item. A task is settled when its run is closed or its session's agent
 * returned since its container started, no message of it is on its way or held, no item of it is
 * undecided, released, being sent, to be sent again or released without arriving, and no push of it
 * waits at the gate. What cannot be read keeps the task.
 *
 * <p><strong>Everything is asked again just before the stop</strong>, under the task's reservation,
 * which every start takes, with its mailbox held, which every message of it goes through, with its
 * session's lock held, which an attach starts a session under, and with its gate taking no push: a
 * run or a session begun, an item held or a push sent since the look is never ended or deleted.
 *
 * <p>Stopped before it is removed, and removed as a person's {@code task remove} without {@code
 * --force}: a task that holds work that never reached the gate stays, stopped.
 */
public final class SettledWatch implements AutoCloseable {

    /** How often it looks while the daemon runs. */
    static final Duration INTERVAL = Duration.ofSeconds(3);

    /** In the task's state while it is stopped to be removed: a daemon that ends goes on there. */
    private static final String REMOVING = "settled-removal";

    private final PoreloContext context;

    private final Consumer<String> log;

    private final Predicate<RunLimit.Waiter> alive;

    private final BiPredicate<String, String> agentMayRun;

    private final TaskInventory inventory;

    private volatile boolean running = true;

    /** Why each task could not be judged or ended, said once until that changes. */
    private final Map<String, String> failing = new HashMap<>();

    private boolean unlisted;

    /**
     * Constructor.
     *
     * @param context The account.
     * @param log Where each task it ended, and each it could not, is said, one line each.
     */
    public SettledWatch(final PoreloContext context, final Consumer<String> log) {
        this(
                context,
                log,
                RunLimit.Waiter::alive,
                (container, agent) ->
                        RunEndedReading.agentMayRunIn(context, context::agents, container, agent));
    }

    /**
     * Constructor for a watch told which processes run.
     *
     * @param context The account.
     * @param log Where it says what it did.
     * @param alive Whether a process still runs.
     * @param agentMayRun Whether a process of a task's agent may still run in its container.
     */
    SettledWatch(
            final PoreloContext context,
            final Consumer<String> log,
            final Predicate<RunLimit.Waiter> alive,
            final BiPredicate<String, String> agentMayRun) {
        this.context = context;
        this.log = log;
        this.alive = alive;
        this.agentMayRun = agentMayRun;
        this.inventory = new TaskInventory(context);
    }

    /**
     * Returns what becomes of a task once it is settled, as its start recorded it.
     *
     * @param context The account.
     * @param container The task.
     * @return It, or {@code null} when the task does not end by itself, or its record does not
     *     read.
     */
    static @Nullable WhenSettled choiceOf(final PoreloContext context, final String container) {
        final TaskProfile profile = profileOf(context, container);
        return profile == null ? null : profile.whenSettled();
    }

    /**
     * Tells whether a task's start is recorded and the record does not read: nobody knows then
     * whether the task ends by itself.
     *
     * @param context The account.
     * @param container The task.
     * @return Whether it is so; {@code false} for a task without a record.
     */
    static boolean unreadable(final PoreloContext context, final String container) {
        return profileOf(context, container) == null && Files.exists(recordOf(context, container));
    }

    private static @Nullable TaskProfile profileOf(
            final PoreloContext context, final String container) {
        return TaskProfile.readFrom(folderOf(context, container));
    }

    private static Path folderOf(final PoreloContext context, final String container) {
        final Path state = context.paths().tasks().containerState(container);
        return Files.isDirectory(state) ? state : context.paths().tasks().taskRecord(container);
    }

    /** Where a task's start is recorded. */
    private static Path recordOf(final PoreloContext context, final String container) {
        return folderOf(context, container).resolve(TaskProfile.FILE);
    }

    /**
     * Forgets that a task is to be removed: somebody starts it again.
     *
     * @param state The task's state directory.
     * @throws IOException If it cannot be forgotten; started then, it could be removed once it is
     *     stopped again.
     */
    static void startedAgain(final Path state) throws IOException {
        Files.deleteIfExists(state.resolve(REMOVING));
    }

    /** Looks once at every task that ends by itself. */
    void passOnce() {
        final Map<String, String> held;
        try {
            held = inventory.held();
        } catch (final IOException | RuntimeException ex) {
            if (!unlisted) {
                log.accept(
                        "could not list the tasks that end by themselves, tried again each pass: "
                                + ex.getMessage());
            }
            unlisted = true;
            return;
        }
        unlisted = false;
        final Set<String> judged = new HashSet<>();
        for (final String container : held.keySet()) {
            final TaskProfile profile = profileOf(context, container);
            if (profile == null && unreadable(context, container)) {
                judged.add(container);
                failed(container, "the record of its start does not read");
                continue;
            }
            if (profile == null || profile.whenSettled() == null) {
                continue;
            }
            judged.add(container);
            try {
                look(container, profile, profile.whenSettled());
                failing.remove(container);
            } catch (final IOException | RuntimeException ex) {
                failed(container, String.valueOf(ex.getMessage()));
            }
        }
        failing.keySet().retainAll(judged);
    }

    /** Says why a task is kept, once until that changes. */
    private void failed(final String container, final String why) {
        if (!why.equals(failing.put(container, why))) {
            log.accept(
                    container
                            + ": is kept, since whether it is settled could not be read or it could"
                            + " not be ended, tried again each pass: "
                            + why);
        }
    }

    /** Ends the task when it is settled; what reads files alone is asked before any program. */
    private void look(
            final String container, final TaskProfile profile, final WhenSettled whenSettled)
            throws IOException {
        if (!nothingWaits(container)) {
            return;
        }
        final ContainerSummary seen = listed(container);
        if (seen == null
                || !settled(container, seen, profile)
                || Boolean.TRUE.equals(MachineBoot.goingDown(context.runner()))) {
            return;
        }
        try {
            new TaskReservations(context)
                    .mutate(
                            container,
                            () ->
                                    UnsentMessages.withoutAPass(
                                            mailbox(container),
                                            context.limits(),
                                            () -> {
                                                alone(
                                                        container,
                                                        seen,
                                                        profile,
                                                        () ->
                                                                end(
                                                                        container,
                                                                        seen,
                                                                        profile,
                                                                        whenSettled));
                                                return Boolean.TRUE;
                                            }));
        } catch (final TaskReservations.ContainerNameTaken ex) {
            // A start has it: its task is in use again.
            return;
        }
    }

    /**
     * Runs something while no session of the task is started and its gate takes no push, or nothing
     * when either goes on now: the next pass looks again.
     */
    private void alone(
            final String container,
            final ContainerSummary task,
            final TaskProfile profile,
            final PushesUnderWay.Work work)
            throws IOException {
        final Path mirror = gateOf(task, profile);
        new TaskSession(context)
                .holdingIfFree(
                        container,
                        () -> {
                            if (mirror == null) {
                                work.run();
                                return Boolean.TRUE;
                            }
                            return PushesUnderWay.whileNone(
                                    mirror, Objects.requireNonNull(profile.branch()), work);
                        });
    }

    /** Asks again and ends the task, its reservation, mailbox, session and gate held. */
    private void end(
            final String container,
            final ContainerSummary seen,
            final TaskProfile profile,
            final WhenSettled whenSettled)
            throws IOException {
        final ContainerSummary now = listed(container);
        if (now == null
                || !Objects.equals(now.id(), seen.id())
                || !now.since().equals(seen.since())
                || now.running() != seen.running()
                || !nothingWaits(container)
                || !settled(container, now, profile)) {
            return;
        }
        final TaskControl control = new TaskControl(context);
        if (now.running()) {
            // Asked while it runs: the session's own end is written in the container.
            final boolean failed = whenSettled == WhenSettled.REMOVE && !endedWell(container);
            final boolean removes = whenSettled == WhenSettled.REMOVE && !failed;
            final TaskControl.Stopped stopped =
                    control.stopRunning(
                            container,
                            () -> {
                                if (removes) {
                                    toRemove(container);
                                }
                            });
            if (stopped.outcome() != TaskControl.Outcome.STOPPED || !stopped.clean()) {
                throw new IOException("its stop did not go through: " + stopped.why());
            }
            log.accept(
                    container
                            + ": stopped, since its agent has ended and nothing of it is held or"
                            + " waiting"
                            + (failed
                                    ? "; not removed, since nothing says that its agent ended"
                                            + " without a failure; remove it with 'porelo task"
                                            + " remove "
                                            + container
                                            + "'"
                                    : ""));
            // What the task sent as it was stopped is on its way: removed only once that is
            // through.
            if (!removes || !nothingWaits(container) || pushWaits(now, profile)) {
                return;
            }
        }
        remove(container, control);
    }

    private void remove(final String container, final TaskControl control) throws IOException {
        final TaskControl.Stopped removed = control.remove(container, false, false);
        if (removed.removed()) {
            log.accept(container + ": removed, as its start asked with --rm");
            return;
        }
        final boolean kept =
                removed.outcome() == TaskControl.Outcome.HOLDS_WORK
                        || removed.outcome() == TaskControl.Outcome.NOTHING_KNOWS
                                && !removed.unasked();
        if (!kept) {
            throw new IOException("its removal did not go through: " + removed.why());
        }
        // A person's to decide from here on: asked again each pass, the answer would be the same.
        startedAgain(context.paths().tasks().containerState(container));
        log.accept(
                container
                        + ": kept stopped and not removed, since "
                        + removed.why()
                        + "; remove it with 'porelo task remove "
                        + container
                        + "'");
    }

    /** Whether the agent of a running task ended and no push of it waits. */
    private boolean settled(
            final String container, final ContainerSummary task, final TaskProfile profile)
            throws IOException {
        if (task.running() ? !agentEnded(container, task, profile) : !toBeRemoved(container)) {
            return false;
        }
        return !pushWaits(task, profile);
    }

    /** Whether no message and no item of the task is on its way, held or waiting. */
    private boolean nothingWaits(final String container) throws IOException {
        return new HoldJournal(context.paths().gate().reviewHolds()).settled(container)
                && UnsentMessages.none(mailbox(container));
    }

    /**
     * Whether the agent ended in this run of its container: an end from before says nothing of a
     * task started again since. A session that is open counts only once its own agent returned.
     */
    private boolean agentEnded(
            final String container, final ContainerSummary task, final TaskProfile profile)
            throws IOException {
        final Instant since;
        try {
            since = Instant.parse(task.since()).truncatedTo(ChronoUnit.SECONDS);
        } catch (final java.time.format.DateTimeParseException ex) {
            throw new IOException("the runtime does not say when it started", ex);
        }
        final RunLimit.Last run =
                RunLimit.last(context.paths().tasks().containerState(container), since, alive);
        if (run == RunLimit.Last.UNREADABLE) {
            throw new IOException("its run's record cannot be read");
        }
        if (run == RunLimit.Last.OPEN) {
            return false;
        }
        final SessionState session = context.sessions().state(container);
        if (session == SessionState.UNKNOWN) {
            throw new IOException("whether its session goes on could not be asked");
        }
        if (session == SessionState.ALIVE || run != RunLimit.Last.ENDED) {
            final AgentExit exit = context.sessions().agentExit(container);
            final Instant at = exit == null ? null : exit.at();
            if (at == null || at.isBefore(since)) {
                return false;
            }
        }
        return profile.agent() == null || !agentMayRun.test(container, profile.agent());
    }

    /**
     * Whether what ended the agent says it ended without a failure. A removal cannot be undone, so
     * an end nothing tells of is none, but one nobody could tell of any more: a run goes on when
     * the terminal it was started in is closed, and is no failure for that.
     */
    private boolean endedWell(final String container) {
        final Path state = context.paths().tasks().containerState(container);
        final Integer run = RunLimit.lastExitCode(state);
        if (run != null) {
            return run == 0;
        }
        if (RunLimit.lastWasLost(state)) {
            return true;
        }
        final AgentExit exit = context.sessions().agentExit(container);
        return exit != null && exit.code() == 0;
    }

    /** Whether the task's push waits for a person at the gate; a gate that does not read throws. */
    private boolean pushWaits(final ContainerSummary task, final TaskProfile profile)
            throws IOException {
        final TaskSources sources = TaskSources.recorded(context, task.name());
        if (!sources.all().isEmpty()) {
            if (task.project() == null || task.task() == null) {
                throw new IOException("its container does not name its project and task");
            }
            // Approved, and not at every repository it was made from yet.
            if (SourceReleases.underWay(
                    GateSupport.mirror(context, task.project(), task.repository()),
                    task.task(),
                    sources)) {
                return true;
            }
        }
        final Path mirror = gateOf(task, profile);
        if (mirror == null || "online".equalsIgnoreCase(task.securityClass())) {
            return false;
        }
        final String ref = profile.branch();
        return new GitGate(context.runner(), mirror, GateMode.GATEKEEPING, null)
                .pending().stream().anyMatch(name -> GitGate.refOf(name).equals(ref));
    }

    /** The mirror of the gate the task pushes to, or {@code null} for a task that has none. */
    private @Nullable Path gateOf(final ContainerSummary task, final TaskProfile profile)
            throws IOException {
        final String ref = profile.branch();
        if (ref == null || !ref.startsWith(GitGate.INCOMING)) {
            return null;
        }
        if (task.project() == null) {
            throw new IOException("its container does not name its project");
        }
        final Path mirror = GateSupport.mirror(context, task.project(), task.repository());
        return Files.notExists(mirror) ? null : mirror;
    }

    private @Nullable ContainerSummary listed(final String container) {
        return context.containers().poreloTasks().stream()
                .filter(each -> each.name().equals(container))
                .findFirst()
                .orElse(null);
    }

    private Mailbox mailbox(final String container) {
        return new Mailbox(context.paths().messaging().mailbox(container));
    }

    private void toRemove(final String container) {
        try {
            Files.writeString(
                    context.paths().tasks().containerState(container).resolve(REMOVING), "");
        } catch (final IOException ex) {
            throw new UncheckedIOException("could not record that it is to be removed", ex);
        }
    }

    /** Whether this watch stopped the task to remove it, and nobody started it since. */
    private boolean toBeRemoved(final String container) {
        return Files.isRegularFile(
                context.paths().tasks().containerState(container).resolve(REMOVING));
    }

    /** Starts looking, on a thread of its own: at once, then every interval. */
    public void start() {
        BackgroundPass.start(
                "porelo-settled",
                () -> {
                    while (running) {
                        passOnce();
                        try {
                            Thread.sleep(context.limits().polling(INTERVAL));
                        } catch (final InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                });
    }

    @Override
    public void close() {
        running = false;
    }
}
