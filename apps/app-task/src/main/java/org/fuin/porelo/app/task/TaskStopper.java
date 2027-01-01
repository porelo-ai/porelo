package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.messaging.TaskConversations;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.TaskSession;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.model.UnhandedWork;
import org.fuin.porelo.app.task.TaskControl.Outcome;
import org.fuin.porelo.app.task.TaskControl.Stopped;
import org.fuin.porelo.app.taskstate.CarriedFolders;
import org.fuin.porelo.app.taskstate.HostDirectories;
import org.fuin.porelo.app.taskstate.MemoryEnding;
import org.fuin.porelo.app.taskstate.TaskGiven;
import org.fuin.porelo.app.taskstate.TaskGuide;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.app.taskstate.TaskRepositories;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.gate.review.HoldJournal;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.runtime.container.ContainerState;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.jspecify.annotations.Nullable;

/**
 * Stopping and removing a task, for {@link TaskControl}.
 *
 * <p>Every entry takes the task's reservation itself, so no caller reaches a stop or a removal
 * without it; a removal keeps the task's records through its own {@link TaskRecordArchive}.
 */
final class TaskStopper {

    private final PoreloContext context;

    /** The host a removal tells. */
    private final java.util.function.Function<PoreloContext, HostPerson> hosts;

    /** Where a removal keeps the task's records before it forgets them. */
    private final TaskRecordArchive archive;

    /** Whether force lets a result go that could not be fetched. */
    private final boolean forceLosesResult;

    /**
     * Constructor.
     *
     * @param context Where podman and the paths come from.
     * @param hosts The host a removal tells.
     */
    TaskStopper(
            PoreloContext context, java.util.function.Function<PoreloContext, HostPerson> hosts) {
        this(context, hosts, true);
    }

    /**
     * Constructor for a removal nobody is asked about.
     *
     * @param context Where podman and the paths come from.
     * @param hosts The host a removal tells.
     * @param forceLosesResult Whether force lets a result go that could not be fetched.
     */
    TaskStopper(
            PoreloContext context,
            java.util.function.Function<PoreloContext, HostPerson> hosts,
            boolean forceLosesResult) {
        this.forceLosesResult = forceLosesResult;
        this.context = context;
        this.hosts = hosts;
        this.archive = new TaskRecordArchive(context);
    }

    /**
     * Stops a task and the helpers beside it, keeping everything it holds.
     *
     * @param container Container name.
     * @return What happened.
     */
    Stopped stop(String container) {
        return stop(container, false, false, false);
    }

    /** How long a start that was called off may take to clean up what it made. */
    static final java.time.Duration START_END_WAIT = java.time.Duration.ofSeconds(60);

    /**
     * Stops a task as {@link #stop(String)} does. A start of it this process serves is called off
     * first and waited for, without the lock on the account's names; its clean-up is the start's
     * own, and this stop then ends what that start left, never what another start made since.
     *
     * @param container Container name.
     * @param ended Told what happened to the task itself, before another start can take its name.
     * @return What happened; {@link Outcome#STILL_RUNNING} when the start did not end in time, or
     *     could not let go of the task.
     */
    Stopped stopStarting(final String container, final java.util.function.Consumer<Stopped> ended) {
        return stopStarting(container, ended, context.limits().machines(START_END_WAIT));
    }

    /** As the other, waiting for the start's end as long as given. */
    Stopped stopStarting(
            final String container,
            final java.util.function.Consumer<Stopped> ended,
            final java.time.Duration limit) {
        final var reservations = new TaskReservations(context);
        TaskReservations.ServedStart start = null;
        try {
            start =
                    ContainerName.isTask(container)
                            ? reservations.callOffStart(container).orElse(null)
                            : null;
            if (start == null) {
                return stop(container, false, false, false, ended);
            }
            if (!start.awaitEnd(limit)) {
                return stillStarting(
                        container
                                + " was still being started, and its start has not ended within "
                                + limit.toSeconds()
                                + " seconds of being told to; stop it again");
            }
            final TaskReservations.ServedStart over = start;
            // As before every stop, outside the lock; a start called off has no agent to ask.
            final TaskSession.Asked answer =
                    start.calledOff() ? null : new TaskSession(context).askAttached(container);
            return reservations
                    .mutateLeft(
                            container,
                            over,
                            () -> {
                                final Stopped stopped = stopLeft(container, over, answer);
                                ended.accept(stopped);
                                return stopped;
                            })
                    .orElseGet(TaskStopper::startEnded);
        } catch (final TaskReservations.ContainerNameTaken ex) {
            if (start == null || start.letGo()) {
                throw ex;
            }
            return stillStarting(
                    container + " may still run: its start ended but could not let go of it");
        } catch (final IOException ex) {
            throw new java.io.UncheckedIOException("Cannot stop a task that was starting", ex);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new org.fuin.porelo.core.process.CalledOff(ex);
        }
    }

    /** Stops what a start left; its own clean-up may have taken the task away whole. */
    private Stopped stopLeft(
            final String container,
            final TaskReservations.ServedStart start,
            final TaskSession.@Nullable Asked answer)
            throws IOException {
        Stopped stopped;
        try {
            stopped = stopClaimed(container, false, false, false, null, null, answer);
        } catch (final org.fuin.porelo.runtime.NotATaskException ex) {
            stopped = refused(Outcome.NOT_A_TASK, null);
        }
        return start.calledOff()
                        && (stopped.outcome() == Outcome.NOT_A_TASK
                                || stopped.outcome() == Outcome.NOTHING_TO_STOP)
                ? startEnded()
                : stopped;
    }

    private static Stopped stillStarting(final String detail) {
        return new Stopped(Outcome.STILL_RUNNING, null, null, false, 0, List.of(), null, detail, 0);
    }

    private static Stopped startEnded() {
        return new Stopped(Outcome.STOPPED, null, null, false, 0, List.of(), null, null, 0);
    }

    /**
     * Stops a task as {@link #stop(String)} does, and does {@code first} just before, only when
     * this stop is the one that stops it running: under the task's reservation, so a stop that came
     * first is never taken for this one.
     *
     * @param container Container name.
     * @param first What is done just before the container is stopped.
     * @return What happened.
     */
    Stopped stopRunning(String container, Runnable first) {
        if (!ContainerName.isTask(container)) {
            return new Stopped(Outcome.NOT_A_TASK, null, null, false, 0, List.of(), null, null, 0);
        }
        try {
            return stopRecorded(container, false, false, false, null, first);
        } catch (org.fuin.porelo.runtime.NotATaskException ex) {
            return new Stopped(Outcome.NOT_A_TASK, null, null, false, 0, List.of(), null, null, 0);
        }
    }

    /**
     * Removes a task: its container, its state, and the workspace inside it.
     *
     * <p>Refuses a running task rather than stopping it as a side effect. Stopping ends an agent's
     * session and removing destroys its work; somebody who typed one of those did not ask for the
     * other, and the two used to be the same command with a flag.
     *
     * @param container Container name.
     * @param rescue Push what the workspace holds to a ref of its own first.
     * @param force Stop it if it runs, and discard work that never reached the gate.
     * @return What happened.
     */
    Stopped remove(String container, boolean rescue, boolean force) {
        if (!ContainerName.isTask(container)) {
            return new Stopped(Outcome.NOT_A_TASK, null, null, false, 0, List.of(), null, null, 0);
        }
        final TaskReservations reservations = new TaskReservations(context);
        try {
            return reservations.mutate(
                    container,
                    () -> {
                        final TaskReservations.Owner pending = reservations.unmade(container);
                        if (pending == null) return removeExisting(container, rescue, force);
                        // A container removed outside Porelo leaves its record saying what it held.
                        final Path state = context.paths().tasks().containerState(container);
                        final String work =
                                force || reservations.goneId(container) == null
                                        ? null
                                        : heldInRecord(container);
                        if (work != null) {
                            return new Stopped(
                                    Outcome.HOLDS_WORK,
                                    work,
                                    null,
                                    false,
                                    0,
                                    List.of(),
                                    state,
                                    null,
                                    0);
                        }
                        // Asked before anything changes: the state goes below, and with it the
                        // only record of the helpers' processes, which a task that may still run
                        // keeps for a removal that tries again.
                        final Stopped kept = keptRunning(context.containers().runs(container));
                        if (kept != null) return kept;
                        // First, before anything is forgotten: a record that cannot be kept
                        // leaves the task as it was, for a removal that tries again.
                        archive.keepRecord(container);
                        final Stopped still =
                                keptRunning(TaskRunner.of(context).reapOrphans(container));
                        if (still != null) return still;
                        new TaskConversations(context)
                                .retire(context, container, pending.project());
                        TaskRecordArchive.deleteTree(
                                context.paths().tasks().containerState(container));
                        new TaskState(context).forget(container);
                        new TaskSession(context).forget(container);
                        new TaskSecrets(context).forget(container);
                        retireDeleting(
                                container, () -> new TaskResult(context.paths()).forget(container));
                        return new Stopped(
                                Outcome.STOPPED, null, null, true, 0, List.of(), null, null, 0);
                    });
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException("Cannot remove an unfinished task", ex);
        }
    }

    /**
     * Refuses a removal of a task the runtime did not say has ended, changing nothing more.
     *
     * @param answer What the runtime said of its run.
     * @return The refusal, or {@code null} when the task has ended.
     */
    private static @Nullable Stopped keptRunning(final RunAnswer answer) {
        return switch (answer) {
            case ENDED -> null;
            case RUNS -> refused(Outcome.STILL_RUNNING, null);
            case UNANSWERED ->
                    new Stopped(
                            Outcome.NOTHING_KNOWS,
                            null,
                            null,
                            false,
                            0,
                            List.of(),
                            null,
                            TaskControl.UNASKED
                                    + ", so nothing was removed; removing it again asks once more",
                            0);
        };
    }

    /**
     * Says why removing a task needs force, changing nothing: the same refusals {@link #remove}
     * gives without it.
     *
     * @param container Container name.
     * @return The answer, or {@code null} when the task would be removed.
     */
    @Nullable Stopped needsForce(String container) {
        final String recorded = context.recordedId(container);
        final ContainerState state =
                context.containers().stateOf(recorded == null ? container : recorded);
        if (state == ContainerState.UNCONFIRMED) {
            return refused(Outcome.STILL_RUNNING, null);
        }
        final String unfetched =
                state == ContainerState.ABSENT ? null : TaskResult.of(context).unfetched(container);
        if (unfetched != null) {
            return resultNotKept(container, unfetched);
        }
        final UnhandedWork.Held held = recordedOf(container);
        if (state != ContainerState.ABSENT && !held.readable()) {
            return refused(Outcome.NOTHING_KNOWS, null);
        }
        return held.phrase() == null ? null : refused(Outcome.HOLDS_WORK, held.phrase());
    }

    private static Stopped refused(Outcome outcome, @Nullable String work) {
        return new Stopped(outcome, work, null, false, 0, List.of(), null, null, 0);
    }

    /**
     * What a task holds that never reached the gate: asked of one that may run, read from its note
     * once it is known to have stopped.
     *
     * @param container The task.
     * @param state What the runtime says of its container.
     * @return What is held; not readable when nobody could look.
     */
    UnhandedWork.Held held(final String container, final ContainerState state) {
        return state == ContainerState.UNCONFIRMED ? heldBy(container) : recordedOf(container);
    }

    /** What a stopped task's note says it holds: the one saved from the runtime folder after it. */
    private UnhandedWork.Held recordedOf(String container) {
        final Path state = context.paths().tasks().containerState(container);
        return UnhandedWork.read(
                Files.isDirectory(state) ? state : context.paths().tasks().taskRecord(container));
    }

    /** What either folder's note says the task held; the runtime folder's first. */
    private @Nullable String heldInRecord(final String container) {
        for (final Path folder :
                List.of(
                        context.paths().tasks().containerState(container),
                        context.paths().tasks().taskRecord(container))) {
            if (Files.isDirectory(folder)) {
                final String work = UnhandedWork.read(folder).phrase();
                if (work != null) return work;
            }
        }
        return null;
    }

    private Stopped removeExisting(String container, boolean rescue, boolean force) {
        if (context.recognizesTasks() && context.recordedId(container) == null) {
            return new Stopped(Outcome.NOT_A_TASK, null, null, false, 0, List.of(), null, null, 0);
        }
        // Not when rescuing: pushing what the workspace holds needs the container up, so refusing a
        // running one here would make --rescue impossible to use.
        if (ContainerName.isTask(container) && !force && !rescue) {
            final String recorded = context.recordedId(container);
            final boolean running =
                    context.containers().stateOf(recorded == null ? container : recorded)
                            == ContainerState.UNCONFIRMED;
            if (running) {
                // What it holds is asked FIRST, and the order is the whole point. Rescuing needs
                // the container up, so a caller told "it is running" would stop it, be told "it
                // holds work", and have to start it again to save that work. Asking now puts the
                // question while the answer can still be acted on.
                final String work = heldBy(container).phrase();
                if (work != null) {
                    return new Stopped(
                            Outcome.HOLDS_WORK,
                            work,
                            null,
                            false,
                            0,
                            List.of(),
                            context.paths().tasks().containerState(container),
                            null,
                            0);
                }
                return new Stopped(
                        Outcome.STILL_RUNNING, null, null, false, 0, List.of(), null, null, 0);
            }
        }
        return stop(container, true, rescue, force);
    }

    /**
     * Stops a task, and removes it when asked.
     *
     * @param container Container name.
     * @param purge Remove the container as well as stopping it.
     * @param rescue Push what the workspace holds to a ref of its own first.
     * @param force Remove it even though work would be lost.
     * @return What happened.
     */
    private Stopped stop(String container, boolean purge, boolean rescue, boolean force) {
        return stop(container, purge, rescue, force, stopped -> {});
    }

    private Stopped stop(
            String container,
            boolean purge,
            boolean rescue,
            boolean force,
            java.util.function.Consumer<Stopped> ended) {
        if (!ContainerName.isTask(container)) {
            return new Stopped(Outcome.NOT_A_TASK, null, null, false, 0, List.of(), null, null, 0);
        }
        try {
            return stopRecorded(container, purge, rescue, force, null, null, ended);
        } catch (org.fuin.porelo.runtime.NotATaskException ex) {
            // Named like a task, no record of it: one never made here, or removed already. Not a
            // failure - the same answer as for a name of no task at all, and nothing done to a
            // container of that name.
            return new Stopped(Outcome.NOT_A_TASK, null, null, false, 0, List.of(), null, null, 0);
        }
    }

    Stopped stop(String container, ContainerState before) {
        return stopRecorded(container, false, false, false, before, null);
    }

    /**
     * Has an online task's gate forget its ref once the task is removed: it was passed on as it was
     * pushed, and a new task of the same name would otherwise have its plain push refused with
     * "fetch first". In every project the gate forgets what the task was started on. Never fatal:
     * the next start of that name forgets it too.
     *
     * @param task The removed task, as podman listed it.
     */
    private void forgetAtGate(final ContainerSummary task, final TaskIdentity identity) {
        if (task.project() == null) {
            return;
        }
        try {
            final org.fuin.porelo.core.project.Project project =
                    GateSupport.byName(context, task.project());
            final org.fuin.porelo.core.project.Repository repository =
                    GateSupport.repository(
                            project,
                            task.repository() == null || task.repository().isBlank()
                                    ? null
                                    : task.repository());
            final org.fuin.porelo.gate.GitGate gate =
                    GateSupport.gate(context, project, repository, null, null);
            if (gate.passesOn(identity.task())) {
                gate.forget(identity.task());
            }
            gate.releaseBase(identity.task());
        } catch (RuntimeException ex) {
            // Left for the next start of that name, which forgets it before the task clones.
        }
    }

    private static void forgetNote(Path state) {
        try {
            Files.deleteIfExists(state.resolve(UnhandedWork.FILE));
        } catch (java.io.IOException ex) {
            // The task stops regardless; a note that stays says what was asked last.
        }
    }

    /**
     * Takes back what Porelo changed in the access lists of directories of this host no task uses
     * any more, the removed one's among them.
     */
    private void settleDirectories() throws java.io.IOException {
        for (final String elsewhere : HostDirectories.of(context).settle()) {
            ProgramLog.line(
                    "porelo: the directory "
                            + elsewhere
                            + " a removed task had is not there any more; the rights the task had in"
                            + " it are taken back once it is there again",
                    "a directory of this host a removed task had is not there any more");
        }
    }

    /** Something a removal deletes. */
    @FunctionalInterface
    private interface Deletion {
        void run() throws java.io.IOException;
    }

    /**
     * Deletes what a removed task kept beside its container - its mailbox, its guide, its
     * repositories file, a reviewer's served repository, its hand-in folder, then {@code more} -
     * and retires its name whatever of that fails: a claim left behind is an unfinished start that
     * refuses its project's removal. What could not be deleted is the removal's failure, said after
     * the retire, and a prune takes it later.
     *
     * @param container The removed task.
     * @param more What else goes before the name is retired.
     */
    private void retireDeleting(String container, Deletion more) {
        // Any failure, not only a checked one: a walk throws an unchecked one, and a delete that
        // threw past the retire left the claim an unfinished start that refused its project's
        // removal.
        Exception failed = null;
        for (final Deletion deletion :
                List.<Deletion>of(
                        () ->
                                new Mailbox(context.paths().messaging().mailbox(container))
                                        .delete(context.limits()),
                        () -> new TaskGuide(context.paths(), container).delete(),
                        () -> new TaskRepositories(context.paths(), container).delete(),
                        () ->
                                org.fuin.porelo.gate.PinnedRepository.remove(
                                        context.paths().tasks().pinnedRepository(container)),
                        () -> new TaskGiven(context.paths()).forget(container),
                        () -> HandIns.of(context).dropParts(container),
                        // Keyed by the task's name, so a new task of the name starts with none.
                        () ->
                                new HoldJournal(context.paths().gate().reviewHolds())
                                        .remove(container),
                        this::settleDirectories,
                        more)) {
            try {
                deletion.run();
            } catch (final java.io.IOException | RuntimeException ex) {
                final Exception cause =
                        ex instanceof java.io.UncheckedIOException unchecked
                                ? unchecked.getCause()
                                : ex;
                if (failed == null) {
                    failed = cause;
                } else {
                    failed.addSuppressed(cause);
                }
            }
        }
        // Retired last, after every delete, and kept so in a reorder: a retired name is free for a
        // new start of its owner, which only the old container, mailbox, state or record refuses
        // (TaskReservations.reserveLocked), so a delete after the retire could take the new task's
        // guide, repositories or handed-back file. A failed delete does not stop the retire, or the
        // claim stays an unfinished start; only the retire's own failure throws here.
        try {
            new TaskReservations(context).retire(container);
        } catch (final java.io.IOException ex) {
            if (failed != null) {
                ex.addSuppressed(failed);
            }
            throw new java.io.UncheckedIOException("Cannot retire task identity", ex);
        }
        if (failed instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failed instanceof java.io.IOException io) {
            throw new java.io.UncheckedIOException(
                    "Removed the task but could not delete its mailbox: " + container, io);
        }
    }

    private Stopped stopRecorded(
            String container,
            boolean purge,
            boolean rescue,
            boolean force,
            @Nullable ContainerState before,
            @Nullable Runnable first) {
        return stopRecorded(container, purge, rescue, force, before, first, stopped -> {});
    }

    /** As the other; what happened is told while no other start can take the name yet. */
    private Stopped stopRecorded(
            String container,
            boolean purge,
            boolean rescue,
            boolean force,
            @Nullable ContainerState before,
            @Nullable Runnable first,
            java.util.function.Consumer<Stopped> ended) {
        try {
            final var reservations = new TaskReservations(context);
            // Before the lock, which every start, stop and removal of the account waits for. Not
            // for a removal, which has no next start, and not in a bulk stop: a panic waits on no
            // agent. Nor where the caller holds the lock already. Without it the stop records no
            // session, and the next start reads the files the agent kept.
            final TaskSession.Asked answer =
                    !purge && before == null && !reservations.holdsLock()
                            ? new TaskSession(context).askAttached(container)
                            : null;
            final TaskReservations.Operation<Stopped> stop =
                    () -> {
                        final Stopped stopped =
                                stopClaimed(container, purge, rescue, force, before, first, answer);
                        ended.accept(stopped);
                        return stopped;
                    };
            return before == null
                    ? reservations.mutate(container, stop)
                    : reservations.mutateRecorded(container, stop);
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException("Cannot reserve task removal", ex);
        }
    }

    private Stopped stopClaimed(
            String container,
            boolean purge,
            boolean rescue,
            boolean force,
            @Nullable ContainerState before,
            @Nullable Runnable first,
            TaskSession.@Nullable Asked asked)
            throws IOException {

        // A bulk stop has already matched these records to its runtime snapshot by id.
        final var identities = new TaskIdentities(context);
        final TaskIdentities.Result identified =
                before == null
                        ? identities.lookup(container, null)
                        : identities.retained(container);
        // A record an older Porelo wrote cannot be read, but the id Porelo recorded beside it names
        // the container it made: stopped and removed by that id, never by its name.
        if (identified instanceof TaskIdentities.Refused refused
                && refused.reason() != TaskIdentities.Reason.MISSING
                && !(refused.reason() == TaskIdentities.Reason.INVALID_RECORD
                        && container.matches(ContainerName.NAME_PATTERN)
                        && context.recordedId(container) != null)) {
            throw new TaskReservations.ContainerNameTaken(container, "", "", null, null);
        }
        final TaskIdentity identity =
                identified instanceof TaskIdentities.Found found ? found.identity() : null;
        if (identity != null && !TaskReservations.matches(context.paths(), identity)) {
            throw new TaskReservations.ContainerNameTaken(container, "", "", null, null);
        }
        final Path state = context.paths().tasks().containerState(container);
        final String recorded = context.recordedId(container);
        if (context.recognizesTasks() && recorded == null) {
            return new Stopped(Outcome.NOT_A_TASK, null, null, false, 0, List.of(), null, null, 0);
        }
        final String id = recorded == null ? container : recorded;
        final java.util.Optional<ContainerSummary> summary =
                purge
                        ? context.containers().poreloTasks().stream()
                                .filter(task -> task.name().equals(container))
                                .findFirst()
                        : java.util.Optional.empty();
        final ContainerState initial = before == null ? context.containers().stateOf(id) : before;
        final boolean known =
                recorded != null || initial != ContainerState.ABSENT || Files.isDirectory(state);
        final boolean running = initial == ContainerState.UNCONFIRMED;

        // After a reboot the runtime directory is gone, and the note saved from it is what knows
        // what the task held: without it every such task answered NOTHING_KNOWS, and a guard that
        // must always be forced is none.
        final UnhandedWork.Held held = held(container, initial);
        final String work = held.phrase();

        // "nobody looked" rather than "held nothing": only the first is a reason to refuse.
        // A rescue of a running task says it in its own words below. One that only seems to run,
        // because the runtime failed between two questions, is refused here as well.
        if (purge
                && initial != ContainerState.ABSENT
                && !held.readable()
                && !force
                && !(running && rescue)) {
            return new Stopped(
                    Outcome.NOTHING_KNOWS,
                    null,
                    null,
                    false,
                    0,
                    List.of(),
                    state,
                    running ? "what it holds could not be read" : null,
                    0);
        }
        if (work != null && purge && !rescue && !force) {
            return new Stopped(Outcome.HOLDS_WORK, work, null, false, 0, List.of(), state, null, 0);
        }
        if (purge && rescue && running && !held.readable() && !force) {
            // Nothing said it holds work because nobody could ask: removing it now would be
            // removing it unrescued.
            return new Stopped(
                    Outcome.RESCUE_FAILED,
                    null,
                    null,
                    false,
                    0,
                    List.of(),
                    state,
                    "what the workspace holds could not be asked, so nothing was removed",
                    0);
        }
        final boolean fetched = TaskResult.of(context).isFetched(container);
        final boolean keepsResult = purge && fetched && !(force && forceLosesResult);
        if (keepsResult && initial != ContainerState.ABSENT) {
            // Before its work is pushed or its agent ended: refused here, it is as it was.
            final String unfetched =
                    running ? fetchResult(container) : TaskResult.of(context).unfetched(container);
            if (unfetched != null) {
                return resultNotKept(container, unfetched);
            }
        }
        String rescued = null;
        if (work != null && rescue) {
            if (!running) {
                return new Stopped(
                        Outcome.RESCUE_NEEDS_IT_RUNNING,
                        work,
                        null,
                        false,
                        0,
                        List.of(),
                        state,
                        null,
                        0);
            }
            final Rescue attempt = rescue(container);
            if (attempt.ref() == null) {
                return new Stopped(
                        Outcome.RESCUE_FAILED,
                        work,
                        null,
                        false,
                        0,
                        List.of(),
                        state,
                        attempt.problem(),
                        0);
            }
            rescued = attempt.ref();
        }

        // The session an attached agent was keeping, read while there is still a container to ask -
        // so starting the task again continues the conversation. A removal has no next start to
        // continue.
        if (running && !purge && asked != null) {
            new TaskSession(context).rememberAttached(container, recorded, asked);
        }

        if (running && !purge) {
            // While its counts and its session can still be read.
            try {
                MemoryEnding.of(context).look(container);
            } catch (IOException ex) {
                ProgramLog.failed(
                        "porelo: why "
                                + container
                                + "'s agent ended was not kept: "
                                + ex.getMessage(),
                        "why a task's agent ended was not kept",
                        ex);
            }
        }

        @Nullable String unrecorded = null;
        if (running && !purge && before == null) {
            // Its own end, before the stop closes the run as stopped. A panic waits for none.
            try {
                RunSettling.of(context).keepIfEnded(container);
            } catch (IOException ex) {
                unrecorded = unwritten(container, ex);
            }
        }

        // Counted first: stopping the container fires the poststop hook, which reaps the helpers
        // and deletes their pid files, leaving nothing to count afterwards.
        final List<ProcessHandle> helpers = TaskLifecycle.running(state);
        final List<ProcessHandle> removing =
                org.fuin.porelo.wire.HelperPid.verified(
                                state.resolve(ContainerService.HELPER + ".pid"))
                        .stream()
                        .toList();
        // What they started, taken before the stop as the stop takes it: a child whose parent is
        // gone is no longer its descendant, and a forced removal kills those that outlive SIGTERM.
        final java.util.Set<ProcessHandle> started = new java.util.LinkedHashSet<>();
        if (force) {
            helpers.stream()
                    .map(org.fuin.porelo.wire.HelperPid::descendants)
                    .forEach(started::addAll);
        }

        // Counted before the container goes, because afterwards there is nothing left to ask; a
        // count the runtime could not give, or that a runtime without the process role cannot, is
        // unknown, never zero.
        final java.util.OptionalLong discarded =
                purge
                        ? context.processes()
                                .map(
                                        told ->
                                                told.addedPaths(
                                                        container,
                                                        new CarriedFolders(
                                                                        context.paths(), container)
                                                                .inContainer()))
                                .orElseGet(java.util.OptionalLong::empty)
                        : java.util.OptionalLong.of(0);

        if (running && !purge && first != null) {
            first.run();
        }
        if (running) {
            // Before its container ends: the process that waits for its run may close it first.
            runEnding(container, purge ? TaskRunRecords.REMOVED : TaskRunRecords.STOPPED);
        }
        String lost = null;
        if (fetched && initial != ContainerState.ABSENT) {
            if (running) {
                endAgent(container);
                lost = fetchResult(container);
            } else {
                lost = TaskResult.of(context).unfetched(container);
            }
            if (lost != null && keepsResult) {
                // It could be fetched a moment ago: the agent is ended, and all else is kept.
                if (running) runEnding(container, null);
                return resultNotKept(container, lost);
            }
            if (lost != null && !purge) {
                ProgramLog.line(
                        "porelo: " + container + "'s result was not fetched: " + lost,
                        "the result of a stopped task was not fetched");
            }
        }
        // What became of the container decides what happens to its helpers: only one the runtime
        // confirms stopped or gone gives them up. One that may still run, because the stop failed
        // or the runtime could not be asked, keeps them and the pid files that name them, for a
        // later stop.
        final Removal removal;
        try {
            if (purge) {
                removal = awaitRemoval(id, context.containers().remove(id));
            } else {
                context.containers().stop(id);
                removal = new Removal(context.containers().stateOf(id), null);
            }
        } catch (RuntimeException ex) {
            if (running) {
                runEnding(container, null);
            }
            throw ex;
        }
        final ContainerState observed = removal.state();
        final boolean gone = observed == ContainerState.ABSENT;
        final boolean ended = gone || observed == ContainerState.TERMINAL;
        if (running && !(purge ? gone : ended)) {
            runEnding(container, null);
        }

        // Taken again: a helper may have started another process while the container went. Only
        // of a helper that is still the one counted: the poststop hook may have reaped it by now,
        // and asked of its id, the runtime lists the children of whatever holds that id next.
        if (force) {
            helpers.stream()
                    .map(org.fuin.porelo.wire.HelperPid::descendants)
                    .forEach(started::addAll);
        }
        if (ended) {
            TaskLifecycle.stopHelpers(state);
            // Its porelo-mcp went with the helpers; the daemon socket opened for it and the socket
            // it bound go here, which no hook knows of.
            McpWiring.stop(context, container);
        }

        if (!known) {
            return new Stopped(
                    Outcome.NOTHING_TO_STOP, null, null, false, 0, List.of(), null, null, 0);
        }

        // Waited for first: termination is asynchronous, so checking straight away reports live
        // processes that are already on their way out.
        final List<ProcessHandle> signalled = new ArrayList<>();
        if (ended) {
            signalled.addAll(started);
            signalled.addAll(helpers);
        }
        awaitEnd(signalled, END_WAIT, context.limits());
        if (force) {
            // What ignored SIGTERM gets SIGKILL, which it cannot ignore.
            final List<ProcessHandle> stubborn =
                    signalled.stream().filter(TaskLifecycle::living).toList();
            stubborn.forEach(ProcessHandle::destroyForcibly);
            awaitEnd(stubborn, END_WAIT, context.limits());
        }
        final List<String> surviving = new ArrayList<>();
        final String left = ended ? ContainerService.clean(context, container) : null;
        if (left != null) {
            surviving.add(left);
        } else if (ended) {
            // It removed the same beside this and ends once it finds nothing left.
            awaitEnd(removing, BUILD_WAIT, context.limits());
        }
        signalled.stream()
                .filter(TaskLifecycle::living)
                .map(alive -> alive.pid() + " " + alive.info().command().orElse("?"))
                .forEach(surviving::add);
        if (!gone && (purge || observed != ContainerState.TERMINAL)) {
            surviving.add(
                    "container "
                            + container
                            + (purge ? " still exists" : " stop unconfirmed")
                            + (removal.refused() == null ? "" : ": " + removal.refused()));
        }
        if (!purge) {
            if (!gone && observed != ContainerState.TERMINAL) {
                forgetNote(state);
                forgetNote(context.paths().tasks().taskRecord(container));
            } else {
                if (running) {
                    if (held.readable()) UnhandedWork.note(state, held);
                    else forgetNote(state);
                    // Whatever stopped it ended its run: left open, its deadline ended the task
                    // again once somebody brought it back after the deadline.
                    try {
                        RunLimit.closed(state);
                    } catch (java.io.IOException ex) {
                        ProgramLog.failed(
                                "porelo: "
                                        + container
                                        + "'s time limit was not closed: "
                                        + ex.getMessage(),
                                "the time limit of a task was not closed",
                                ex);
                    }
                    new TaskState(context).save(container);
                }
                // Whether it ran when asked or something else stopped it before: the stop is its
                // end, and a record left open would show a task nobody can stop as running. A run
                // that ended by itself and was never settled is settled first, so it keeps its own
                // end, which a stop only writes into a record still open.
                try {
                    final RunSettling.Before settled =
                            running
                                    ? RunSettling.Before.NOTHING
                                    : RunSettling.of(context).keepBeforeStart(container, false);
                    // Too soon to say how it ended: left open for its settlement, not called a
                    // stop.
                    if (settled != RunSettling.Before.TOO_SOON) {
                        new TaskRunRecords(context).stopped(container);
                    }
                } catch (java.io.IOException ex) {
                    unrecorded = unwritten(container, ex);
                }
                // One that had to be fetched was, while the task still ran.
                if (running && !fetched) {
                    takeResult(container);
                }
            }
        }
        if (gone || observed == ContainerState.TERMINAL) {
            new TaskConversations(context).stopWaiting(container);
        }
        // Out of its rooms where its next start brings it back, or a room counts it as running. Not
        // in a bulk stop: a panic asks no transport anything.
        if (!purge
                && before == null
                && identity != null
                && (gone || observed == ContainerState.TERMINAL)) {
            new TaskConversations(context)
                    .leave(
                            context,
                            container,
                            identity.project(),
                            ProgramLog.writer(
                                    "a stopped task did not leave a conversation as it should"));
        }
        final boolean removed = purge && gone;
        final String resultLost =
                removed && lost != null
                        ? "its result is lost, as it was not fetched: " + lost
                        : null;
        if (resultLost != null) {
            ProgramLog.line(
                    "porelo: " + container + ": " + resultLost,
                    "the result of a removed task is lost");
        }
        if (removed) {
            // First, before anything is forgotten: a record that cannot be kept leaves the task's
            // records, so 'task remove' reaches it again and tries once more.
            archive.keepRecord(container);
            archive.closeJournal(container);
            new TaskUsage(context).archive(container);
            if (identity != null) summary.ifPresent(task -> forgetAtGate(task, identity));
            // Read before the records that say it go: the project a task belongs to is not in its
            // name, where both halves may hold hyphens.
            final String project = identity == null ? null : identity.project();
            final TaskSecrets secrets = new TaskSecrets(context);
            secrets.forget(container);
            TaskRecordArchive.deleteTree(state);
            new TaskSession(context).forget(container);
            new TaskState(context).forget(container);
            // A vault that is locked keeps them until the next task started prunes them: a removal
            // is not refused for want of a passphrase.
            // The host is told whether or not its start reached it: the task's key in the vault
            // cannot say so while the vault is locked, and a record left behind refuses the next
            // start of the same name. A task the host never recorded is answered as such.
            final HostPerson host = hosts.apply(context);
            if (identity != null && onHost(host, identity.task())) {
                try {
                    host.end(identity.project(), identity.task());
                } catch (final HostPerson.Refused ex) {
                    // The removal goes on; a host that cannot be told now drops the token when the
                    // certificate expires, and its words say what the next start of the name meets.
                    final String words = String.valueOf(ex.getMessage());
                    if (ex.code() != 65 || !words.contains(" is not recorded for ")) {
                        ProgramLog.line(
                                "porelo: the host still records task "
                                        + identity.task()
                                        + ": "
                                        + words,
                                "the host still records a task that ended");
                    }
                }
            }
            // Out of its project's conversations: its account there ends with it.
            new TaskConversations(context).retire(context, container, project);
            // Taken once more, and kept past the removal for whoever reads it; its next start ends
            // it.
            try {
                TaskResult.of(context).ended(container);
            } catch (final java.io.IOException ex) {
                ProgramLog.failed(
                        "porelo: the file "
                                + container
                                + " hands back could not be kept: "
                                + ex.getMessage(),
                        "the file a task hands back could not be kept",
                        ex);
            }
            // The mailbox outlives the container on purpose, so this is the one place it ends.
            retireDeleting(container, () -> {});
        }
        return new Stopped(
                Outcome.STOPPED,
                work,
                rescued,
                removed,
                helpers.size(),
                List.copyOf(surviving),
                removed || !Files.isDirectory(state) ? null : state,
                surviving.isEmpty() ? resultLost : "still running: " + String.join(", ", surviving),
                removed ? (discarded.isPresent() ? discarded.getAsLong() : null) : Long.valueOf(0),
                unrecorded);
    }

    /** Refuses a removal that would take the only copy of a task's result with it. */
    private Stopped resultNotKept(final String container, final String why) {
        return new Stopped(
                Outcome.NOTHING_KNOWS,
                null,
                null,
                false,
                0,
                List.of(),
                context.paths().tasks().containerState(container),
                TaskControl.RESULT_NOT_KEPT + why,
                0);
    }

    /**
     * Fetches the result of a running task whose box is not on this machine.
     *
     * @return Why it was not fetched, or {@code null} when it was, or there is none.
     */
    private @Nullable String fetchResult(final String container) {
        final TaskResult result = TaskResult.of(context);
        try {
            final String unusable = result.fetchAtEnd(container);
            if (unusable != null) {
                ProgramLog.line(
                        "porelo: " + unusable, "the result of a stopped task can never be saved");
            }
            return result.unfetched(container);
        } catch (final IOException ex) {
            return "it could not be noted on this machine: " + ex.getMessage();
        }
    }

    /** Says that how a task's run ended could not be kept. */
    static String unwritten(final String container, final IOException cause) {
        return "the end of " + container + "'s work record was not written: " + cause.getMessage();
    }

    /**
     * Ends every process of the agent's in the task, so that nothing writes its result between the
     * moment it is fetched and the stop.
     */
    private void endAgent(final String container) {
        try {
            final CommandResult ended =
                    context.commands()
                            .askAsRun(
                                    container,
                                    List.of("/bin/sh", "-c", "kill -9 -1"),
                                    context.limits().machines(AGENT_END));
            if (!NOT_RUN.contains(ended.exitCode())) {
                // With no process left to end it fails, which is as good.
                return;
            }
        } catch (final RuntimeException ex) {
            // Said below as one the runtime refused, or that did not answer in time.
        }
        ProgramLog.line(
                "porelo: the agent of "
                        + container
                        + " could not be ended before its result is taken; what it writes until the"
                        + " stop may be lost",
                "a task's agent could not be ended before its result was taken");
    }

    /** How long the agent's end may take: a process of its own may hold up the shell it runs in. */
    private static final java.time.Duration AGENT_END = java.time.Duration.ofSeconds(5);

    /** The exit codes with which podman says that the command itself never ran, or got lost. */
    private static final List<Integer> NOT_RUN = List.of(125, 126, 127, 255);

    /**
     * Takes the file the task hands back, again where a listing at its start found it missing; a
     * file once handed stays as handed. Never fails the stop.
     */
    private void takeResult(final String container) {
        try {
            final String unusable = TaskResult.of(context).takeAtEnd(container);
            if (unusable != null) {
                ProgramLog.line(
                        "porelo: " + unusable, "the result of a stopped task can never be saved");
            }
        } catch (final IOException ex) {
            ProgramLog.failed(
                    "porelo: " + container + "'s result was not taken: " + ex.getMessage(),
                    "the result of a task was not taken",
                    ex);
        }
    }

    /** Marks the task's open run as being ended, or takes that back; never fails the stop. */
    private void runEnding(final String container, final @Nullable String outcome) {
        try {
            new TaskRunRecords(context).runEnding(container, outcome);
        } catch (IOException | RuntimeException ex) {
            ProgramLog.failed(
                    "porelo: how "
                            + container
                            + "'s run is being ended was not kept: "
                            + ex.getMessage(),
                    "how a task's run is being ended was not kept",
                    ex);
        }
    }

    /**
     * Describes what the agent has done and not handed back, or {@code null} when there is none.
     *
     * <p>Only answerable while the container runs, which is why it is asked before anything is
     * stopped.
     *
     * <p>Public on {@link TaskControl} because the end of an attached run asks it too, and for the
     * same reason: a workspace lives in the container's own writable layer, so removing the
     * container destroys it. Asking here and not there was the difference between {@code task stop
     * --purge}, which refuses, and walking out of a shell, which did not.
     *
     * @param container Container name.
     * @return What is held, or {@code null}.
     */
    UnhandedWork.Held heldBy(String container) {
        return UnhandedWork.ask(context.commands(), container);
    }

    /**
     * Pushes what the agent never handed back, under a ref of its own.
     *
     * <p>Rescued work is not work an agent offered up, so it lands beside the reviewed ref rather
     * than in it. Only a gated task can be rescued: one that pushes straight to a real upstream has
     * no place to put unreviewed work.
     *
     * <p>The push runs in the workspace the agent writes, so as the agent and with the agent's own
     * configuration in reach; the rescue counts only once the gate's mirror holds the ref.
     *
     * @param container Container name.
     * @return The ref it landed on, or {@code null} when it did not.
     */
    private Rescue rescue(String container) {

        final CommandResult reference =
                context.commands()
                        .ask(
                                container,
                                Map.of(),
                                List.of("sh", "-c", "printf '%s' \"$PORELO_TASK_REF\""));
        if (!reference.successful()) {
            return new Rescue(
                    null, "the task has no gate ref, so there is nowhere to rescue it to");
        }
        final String taskRef = reference.trimmedOutput();
        if (!taskRef.startsWith(org.fuin.porelo.gate.GitGate.INCOMING)
                || taskRef.length() == org.fuin.porelo.gate.GitGate.INCOMING.length()) {
            return new Rescue(
                    null,
                    "this task pushes straight to its upstream, so unreviewed work"
                            + " cannot be rescued without publishing it");
        }
        // Apart from every task's ref, so no task's name reaches it.
        final String rescueRef =
                org.fuin.porelo.gate.GitGate.RESCUES
                        + taskRef.substring(org.fuin.porelo.gate.GitGate.INCOMING.length());
        final CommandResult pushed =
                context.commands()
                        .ask(
                                container,
                                Map.of("PORELO_TASK_REF", rescueRef),
                                TaskWorkspace.pushCommand());
        // The output is checked as well as the exit code: this answer decides whether a container
        // holding the only copy of something is removed, so "it did not fail" is not enough.
        if (!pushed.successful() || pushed.trimmedOutput().contains("nothing to push")) {
            return new Rescue(
                    null,
                    "could not push the work: "
                            + (pushed.trimmedOutput().isEmpty()
                                    ? pushed.standardError().strip()
                                    : pushed.trimmedOutput()));
        }
        // The push's own answer is the agent's configuration speaking: a url rewrite, a push URL
        // or a hook of the agent's can have it succeed somewhere else. Only the gate's mirror,
        // which only Porelo writes, says the work arrived - as the very commit the script said it
        // pushed, so a ref left or planted earlier at another commit does not count.
        final String commit = pushed.trimmedOutput().lines().reduce((x, y) -> y).orElse("");
        final String problem = arrival(container, rescueRef, commit);
        if (problem != null) {
            return new Rescue(null, problem);
        }
        return new Rescue(rescueRef, null);
    }

    /**
     * Asks the gate's own mirror of the task's repository whether a ref holds the commit pushed.
     *
     * <p>Fails closed: a task whose project or mirror cannot be found, or a git that cannot answer,
     * has not been shown to hold it.
     *
     * @return {@code null} when it does, else why it was not shown to.
     */
    private @Nullable String arrival(String container, String ref, String commit) {
        if (!commit.matches("[0-9a-f]{40}|[0-9a-f]{64}")) {
            return "could not push the work: the push did not say which commit it sent";
        }
        final @Nullable String mirrorHas;
        try {
            final java.util.Optional<org.fuin.porelo.runtime.ContainerSummary> task =
                    context.containers().poreloTasks().stream()
                            .filter(each -> each.name().equals(container))
                            .findFirst();
            if (task.isEmpty() || task.get().project() == null) {
                return "the gate's mirror could not be asked: the task names no project";
            }
            final String repository = task.get().repository();
            final java.nio.file.Path mirror =
                    GateSupport.mirror(
                            context,
                            task.get().project(),
                            repository == null || repository.isBlank() ? null : repository);
            mirrorHas =
                    new org.fuin.porelo.gate.GitGate(
                                    context.runner(),
                                    mirror,
                                    org.fuin.porelo.gate.GateMode.GATEKEEPING,
                                    null)
                            .commitAt(ref);
        } catch (RuntimeException ex) {
            return "the gate's mirror could not be asked: " + ex.getMessage();
        }
        if (mirrorHas == null) {
            return "the push did not reach the gate: its mirror has no "
                    + ref
                    + ", so the work was not taken as rescued";
        }
        return mirrorHas.equals(commit)
                ? null
                : "the push did not reach the gate: its mirror's "
                        + ref
                        + " is at another commit than the one pushed";
    }

    /** An attempted rescue: the ref it landed on, or why it did not. */
    private record Rescue(@Nullable String ref, @Nullable String problem) {}

    /**
     * Says whether this machine is a host to tell of a task's end; where that cannot be read the
     * removal goes on, tells none, and says why and what it leaves: a host keeps the task's record,
     * which refuses the next start of the name.
     */
    private static boolean onHost(final HostPerson host, final String task) {
        try {
            return host.present();
        } catch (final HostPerson.Refused ex) {
            ProgramLog.failed(
                    "porelo: no host was told that task "
                            + task
                            + " ended: "
                            + ex.getMessage()
                            + "; if this machine is a host, the host keeps the task's record, and"
                            + " the next start of that name is refused until the installation kind"
                            + " can be read and the task is removed again",
                    "no host was told that a task ended",
                    ex);
            return false;
        }
    }

    /** How long a removal waits for its container to go before it names it a survivor. */
    static final java.time.Duration REMOVAL_WAIT = java.time.Duration.ofSeconds(3);

    /** How long a stop waits for the processes it signalled to end. */
    static final java.time.Duration END_WAIT = java.time.Duration.ofSeconds(2);

    /** How long the helper that removes what builds started has once all of that is gone. */
    static final java.time.Duration BUILD_WAIT = java.time.Duration.ofSeconds(10);

    /** How often a removal or a stop looks whether what it waits for is gone. */
    static final java.time.Duration LOOK = java.time.Duration.ofMillis(100);

    /** How often a stop looks whether the processes it signalled ended. */
    static final java.time.Duration END_LOOK = java.time.Duration.ofMillis(50);

    /**
     * What became of a container a removal asked the runtime to remove.
     *
     * @param state Its state when last asked.
     * @param refused The runtime's last refusal of the removal, or {@code null}.
     */
    private record Removal(ContainerState state, @Nullable String refused) {}

    /**
     * Waits a bounded time for a removed container to go.
     *
     * <p>The stop's cleanup of the container runs beside the removal, so the runtime may still list
     * it a moment after the removal returned, or refuse a removal that raced that cleanup; one
     * refused is asked once more when the container stands stopped, its cleanup over.
     */
    private Removal awaitRemoval(String id, @Nullable String refused) {
        final long deadline = System.nanoTime() + context.limits().machines(REMOVAL_WAIT).toNanos();
        final java.time.Duration look = context.limits().polling(LOOK);
        @Nullable String reason = refused;
        boolean retried = false;
        while (true) {
            final ContainerState state = context.containers().stateOf(id);
            if (state == ContainerState.ABSENT) {
                return new Removal(state, null);
            }
            if (reason != null && !retried && state == ContainerState.TERMINAL) {
                retried = true;
                reason = context.containers().forceRemove(id);
                continue;
            }
            if (System.nanoTime() >= deadline) {
                return new Removal(state, reason);
            }
            try {
                Thread.sleep(look);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return new Removal(state, reason);
            }
        }
    }

    /**
     * Waits up to a limit, under the account's factors, until none of the processes is living. A
     * zombie counts as ended.
     */
    private static void awaitEnd(
            List<ProcessHandle> processes,
            java.time.Duration wait,
            org.fuin.porelo.wire.LimitFactors limits) {
        final long deadline = System.nanoTime() + limits.machines(wait).toNanos();
        final java.time.Duration look = limits.polling(END_LOOK);
        while (processes.stream().anyMatch(TaskLifecycle::living) && System.nanoTime() < deadline) {
            try {
                Thread.sleep(look);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
