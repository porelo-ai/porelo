package org.fuin.porelo.app.task;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.TaskConversations;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.model.UnhandedWork;
import org.fuin.porelo.app.taskstate.TaskGiven;
import org.fuin.porelo.app.taskstate.TaskGuide;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.app.taskstate.TaskRepositories;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.fuin.porelo.wire.WhenSettled;
import org.jspecify.annotations.Nullable;

/**
 * What a start that ends without handing its task on takes back, and what a finished run removes:
 * the container, the helpers, the task's state, mailbox and place in the conversations.
 *
 * <p>What the start made is recorded here, in order, as its steps make it: the container's id, each
 * helper process, the start having begun to launch, and the hand-over. The clean-up reads those
 * entries and nothing else of what was made.
 */
final class LaunchCleanup {

    /** What the clean-up reads from the launch, which keeps the rest of its state. */
    interface Port {

        /** Whether the container is left as it is when its run ends. */
        boolean keep();

        /** Whether the task reads its whole project: asked for now, or made so. */
        boolean reads(String container);

        /** Whether a start that fails now removes its container rather than keeping it. */
        boolean discarding();

        /** The project whose conversations the start took the task into, or {@code null}. */
        @Nullable Project enrolledIn();

        /** Whether the start took the task into its project's conversations. */
        boolean enrolledInConversations();

        /** Keeps that a clean-up did not go through. */
        void cleanUpFailed();

        /** Keeps whether everything the start made for the task is gone again. */
        void forgotten(boolean all);

        /** Writes how to bring back what the start started, where its stop could not. */
        void writeResumeRecord(String container, StartNotices notices);
    }

    /** One thing a start made or did, recorded in the order it happened. */
    private sealed interface Made {

        /** The start began to launch: it is making a task, not bringing one back. */
        record Launching() implements Made {}

        /** The container the start created, by the id podman gave back. */
        record Container(String id) implements Made {}

        /** A helper process the start started, by its own handle. */
        record Helper(ProcessHandle handle) implements Made {}

        /** The container the start created is gone: its own clean-up removed it. */
        record Removed(String id) implements Made {}

        /** Every helper started before, and all each had started, was seen to have ended. */
        record HelpersEnded() implements Made {}

        /** The task was handed on, to a session or a run. */
        record HandedOver() implements Made {}
    }

    private final PoreloContext context;

    private final Port port;

    private final List<Made> made = new CopyOnWriteArrayList<>();

    /** Whether a start that fails now removes the task it made, whatever discarding says. */
    private volatile boolean removing;

    /** Starts this start's helpers while it may be interrupted, or {@code null}. */
    private volatile @Nullable HelperStarts starts;

    /**
     * Constructor.
     *
     * @param context Where the task's state and podman come from.
     * @param port What the clean-up reads from the launch.
     */
    LaunchCleanup(final PoreloContext context, final Port port) {
        this.context = context;
        this.port = port;
    }

    /** Begins a launch: nothing is made yet and nothing handed on. */
    void begin() {
        endUnhanded();
        starts = HelperStarts.armed(context);
        removing = false;
        made.clear();
        made.add(new Made.Launching());
    }

    /**
     * Records the container the start created.
     *
     * @param id The id podman gave back.
     */
    void created(final String id) {
        made.add(new Made.Container(id));
    }

    /**
     * Starts a helper of this start, which ends with this process until the task is handed on or
     * the start is cleaned up.
     *
     * @param builder What to start.
     * @return The helper.
     * @throws java.io.IOException It could not be started.
     */
    Process startHelper(final ProcessBuilder builder) throws java.io.IOException {
        final HelperStarts armed = starts;
        final Process process = armed == null ? builder.start() : armed.start(builder);
        helperStarted(process.toHandle());
        return process;
    }

    /** Ends what the start started, as this process's end does while the task is not handed on. */
    void interrupted() {
        final HelperStarts armed = starts;
        if (armed != null) {
            armed.interrupted();
        }
    }

    /** Ends the helpers of a launch that came to its end without handing its task on. */
    void endUnhanded() {
        final HelperStarts armed = starts;
        starts = null;
        if (armed != null) {
            armed.close();
        }
    }

    /**
     * Records a helper process the start started.
     *
     * @param helper Its handle.
     */
    void helperStarted(final ProcessHandle helper) {
        made.add(new Made.Helper(helper));
    }

    /**
     * Makes a start that fails from now on remove the task it made rather than keep it: one whose
     * network block was not shown to hold or whose resolver, proxy or forwarder did not come up,
     * which nobody worked in and nothing may bring back as it is. Only the container this start
     * created is removed; one it did not make is not touched.
     */
    void removeOnRefusal() {
        removing = true;
    }

    /** Records that the task was handed on. */
    void handOver() {
        if (!handedOver()) {
            made.add(new Made.HandedOver());
        }
        final HelperStarts armed = starts;
        starts = null;
        if (armed != null) {
            armed.handOn();
        }
    }

    /** Whether the task was handed on, to a session or a run. */
    boolean handedOver() {
        return made.stream().anyMatch(Made.HandedOver.class::isInstance);
    }

    /**
     * Says whether nothing of the task a start made is left: it was never handed on, and this
     * start's own clean-up saw the container gone and every helper ended. A removal that failed or
     * could not be confirmed is none.
     */
    boolean undone() {
        final String id = createdId();
        boolean removed = false;
        boolean ended = false;
        for (final Made entry : made) {
            if (entry instanceof Made.Removed gone) {
                removed = gone.id().equals(id);
            } else if (entry instanceof Made.HelpersEnded) {
                ended = true;
            } else if (entry instanceof Made.Helper) {
                ended = false;
            }
        }
        return removed && ended && !handedOver();
    }

    /** Whether a start that fails now keeps its task: only one handed over and asked to be kept. */
    boolean keptIfHanded() {
        return handedOver() && port.keep();
    }

    private boolean launching() {
        return made.stream().anyMatch(Made.Launching.class::isInstance);
    }

    private @Nullable String createdId() {
        String id = null;
        for (final Made entry : made) {
            if (entry instanceof Made.Container container) {
                id = container.id();
            }
        }
        return id;
    }

    private List<ProcessHandle> ownHelpers() {
        return made.stream()
                .filter(Made.Helper.class::isInstance)
                .map(entry -> ((Made.Helper) entry).handle())
                .toList();
    }

    /**
     * Removes a task that finished, and holds one that failed.
     *
     * <p><strong>A failure is kept, because nobody can ask for that in advance.</strong> {@code
     * --keep} has to be decided before the run, and the run an operator wants to look at is the one
     * that went wrong - which is known only afterwards. So a non-zero exit stops the container
     * rather than removing it: the workspace, the logs and anything that never reached the gate
     * stay where they are, {@code task attach} offers to bring it back, and discarding it is a
     * separate decision made by name.
     *
     * <p>Stopped through {@link TaskControl}, not by leaving it running: a task nobody is watching
     * that still holds a firewall, a gate and a credential proxy is not "kept", it is abandoned.
     * That is also what writes down what the workspace held.
     *
     * @param container Container name.
     * @param code Exit code of the run.
     * @param notices Where the decision is said, and what survived.
     * @return The run's failure, or 70 if cleanup of a successful run failed.
     */
    int cleanUp(String container, int code, StartNotices notices) {
        return cleanUp(container, code, port.keep(), notices);
    }

    /**
     * Removes a task that finished, and holds one that failed, as {@link #cleanUp(String, int,
     * StartNotices)} does.
     *
     * @param container Container name.
     * @param code Exit code of the run.
     * @param keep Whether the container is left as it is; a start that failed never is.
     * @param notices Where the decision is said, and what survived.
     * @return The run's failure, or 70 if cleanup of a successful run failed.
     */
    int cleanUp(String container, int code, boolean keep, StartNotices notices) {
        try {
            return cleanUpOrFail(container, code, keep, notices);
        } catch (final RuntimeException ex) {
            // Said, never in its place: what failed while cleaning up replaced the refusal that
            // caused the clean-up, and a start refused for its agent answered over the socket that
            // its container was no task Porelo made.
            port.cleanUpFailed();
            TaskLaunch.warn(
                    notices, StartLines.PREFIX + "cleaning up after it failed: " + ex.getMessage());
            return failedIfZero(code);
        } finally {
            endUnhanded();
        }
    }

    /** The code a run that succeeded ends with when its clean-up failed. */
    private static final int CLEAN_UP_FAILED_CODE = 70;

    /**
     * The code a run ends with once its clean-up did not go through: its own failure, or, for a run
     * that succeeded, that the clean-up failed.
     */
    private static int failedIfZero(final int code) {
        return code == 0 ? CLEAN_UP_FAILED_CODE : code;
    }

    /**
     * Notes that a task stopped before it was handed on holds nothing, where its stop could not
     * say: before its workspace is a checkout nothing can be asked, and the removal its start names
     * then refused without {@code --force} a task nobody had worked in.
     *
     * @param container The task.
     */
    void heldNothing(String container) {
        final UnhandedWork.Held nothing = new UnhandedWork.Held(true, 0, 0, null);
        for (final java.nio.file.Path where :
                java.util.List.of(
                        context.paths().tasks().containerState(container),
                        context.paths().tasks().taskRecord(container))) {
            if (!UnhandedWork.read(where).readable()) {
                UnhandedWork.note(where, nothing);
            }
        }
    }

    /** Says what a clean-up's stop left running, and keeps that it did not go through. */
    private boolean cleanedBy(TaskControl.Stopped stopped, StartNotices notices) {
        final boolean clean = TaskLaunch.reportStop(stopped, notices);
        if (!clean) {
            port.cleanUpFailed();
        }
        return clean;
    }

    /** Records that the container this start created is gone, once its removal says so. */
    private void keepRemoved(final TaskControl.Stopped stopped) {
        final String id = createdId();
        if (id != null && stopped.removed()) {
            made.add(new Made.Removed(id));
        }
    }

    /**
     * Ends what a start made for a container podman never made: its place in the project's
     * conversations, its mailbox, its guide and its state, as {@code task remove} ends them for a
     * task. Without a recorded container, no removal reached them, and the account stayed at the
     * transport until a prune forgot the only secret that could retire it.
     *
     * @param container Container name.
     * @param notices Where what could not be ended is said.
     */
    private void forgetUnmade(String container, StartNotices notices) {
        final Project enrolled = port.enrolledIn();
        if (enrolled == null) {
            // Refused before it joined anything: nothing of it was made.
            port.forgotten(true);
            return;
        }
        final NoticeWriter retiring = NoticeWriter.of(notices, Notice.Stream.ERR);
        boolean all =
                !port.enrolledInConversations()
                        || new TaskConversations(context).retire(enrolled, container, retiring);
        retiring.flush();
        try {
            new Mailbox(context.paths().messaging().mailbox(container)).delete(context.limits());
            new TaskGuide(context.paths(), container).delete();
            new TaskResult(context.paths()).forget(container);
            new TaskGiven(context.paths()).forget(container);
        } catch (java.io.IOException ex) {
            all = false;
            notices.notice(
                    Notice.warning(
                            StartLines.PREFIX
                                    + "could not delete the mailbox of "
                                    + container
                                    + ": "
                                    + ex));
        }
        try {
            new TaskRepositories(context.paths(), container).delete();
        } catch (java.io.IOException ex) {
            all = false;
            notices.notice(
                    Notice.warning(
                            StartLines.PREFIX
                                    + "could not delete what "
                                    + container
                                    + " was to read: "
                                    + ex));
        }
        final java.nio.file.Path state = context.paths().tasks().containerState(container);
        if (java.nio.file.Files.isDirectory(state)) {
            try (java.util.stream.Stream<java.nio.file.Path> paths =
                    java.nio.file.Files.walk(state)) {
                for (final java.nio.file.Path path :
                        paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    java.nio.file.Files.deleteIfExists(path);
                }
            } catch (java.io.IOException ex) {
                all = false;
                notices.notice(
                        Notice.warning(
                                StartLines.PREFIX
                                        + "could not delete the state of "
                                        + container
                                        + ": "
                                        + ex));
            }
        }
        notices.flush();
        // Everything it made is gone again: its claim would only hold the name and the vault.
        port.forgotten(all);
    }

    private int cleanUpOrFail(String container, int code, boolean keep, StartNotices notices) {
        final boolean failedOwn = launching() && !handedOver() && code != 0;
        if (!failedOwn) {
            return cleanUpRecorded(container, code, keep, notices);
        }
        final String onDisk = context.recordedId(container);
        final String made = createdId();
        if (made != null && !made.equals(onDisk)) {
            return removeUnrecorded(container, made, onDisk == null, code, notices);
        }
        // The helpers it leaves, taken before its stop reaps them by their pid files and forgets
        // those: a stop only asks, and a broker that came up and ignores SIGTERM outlived the
        // start that failed after it. The state's only when the name's record is this start's.
        final java.util.Set<ProcessHandle> helpers = new java.util.LinkedHashSet<>(ownHelpers());
        final boolean named = made != null || onDisk == null;
        if (named) {
            helpers.addAll(
                    TaskLifecycle.running(context.paths().tasks().containerState(container)));
        }
        try {
            return cleanUpRecorded(container, code, keep, notices);
        } finally {
            // Asked once its clean-up is over, of a container this start made: only one the runtime
            // confirms has ended loses its helpers; one that still runs, or that it cannot say has
            // ended, keeps them rather than lose them.
            final org.fuin.porelo.runtime.container.RunAnswer answer =
                    made == null
                            ? org.fuin.porelo.runtime.container.RunAnswer.ENDED
                            : context.containers().runs(container);
            if (answer != org.fuin.porelo.runtime.container.RunAnswer.ENDED) {
                port.cleanUpFailed();
                TaskLaunch.warn(
                        notices,
                        StartLines.PREFIX
                                + "still running: the helpers of "
                                + container
                                + ", since "
                                + (answer == org.fuin.porelo.runtime.container.RunAnswer.RUNS
                                        ? "it still runs"
                                        : TaskControl.UNASKED));
            } else if (!org.fuin.porelo.wire.HelperPid.endAll(
                    helpers,
                    context.limits().machines(GateWiring.HELPER_GRACE),
                    context.limits())) {
                TaskLaunch.warn(
                        notices, StartLines.PREFIX + "still running: a helper of " + container);
            } else {
                this.made.add(new Made.HelpersEnded());
            }
        }
    }

    /**
     * Removes the container a failed start made when the name's record does not name it: the first
     * id record failed after the create. Every stop of a task resolves it from that record, and
     * refused this one, so the container stayed, recorded nowhere, and the broker the start had
     * started ran on. Removed by the id its create gave back, and its helpers ended by the handles
     * it holds, and by its pid files when no record names another start.
     *
     * @param container The task.
     * @param made The id its create gave back.
     * @param unrecorded Whether no record names any container for the name.
     * @param code The start's failure.
     * @param notices Where what survived is said.
     * @return The start's failure.
     */
    private int removeUnrecorded(
            final String container,
            final String made,
            final boolean unrecorded,
            final int code,
            final StartNotices notices) {
        context.containers().remove(made);
        final org.fuin.porelo.runtime.container.ContainerState left =
                context.containers().stateOf(made);
        if (left != org.fuin.porelo.runtime.container.ContainerState.ABSENT) {
            notices.notice(
                    Notice.warning(
                            StartLines.PREFIX
                                    + "still running: container "
                                    + container
                                    + " ("
                                    + made
                                    + ")"));
        } else {
            this.made.add(new Made.Removed(made));
        }
        if (left == org.fuin.porelo.runtime.container.ContainerState.UNCONFIRMED) {
            // It may still run, or the runtime could not say: its helpers and the state that
            // names them stay with it, for a removal that tries again.
            notices.notice(
                    Notice.warning(
                            StartLines.PREFIX + "still running: the helpers of " + container));
            notices.flush();
            return code;
        }
        final boolean ended =
                unrecorded
                        ? TaskLifecycle.endHelpers(
                                context.paths().tasks().containerState(container),
                                ownHelpers(),
                                context.limits().machines(GateWiring.HELPER_GRACE),
                                context.limits())
                        : org.fuin.porelo.wire.HelperPid.endAll(
                                ownHelpers(),
                                context.limits().machines(GateWiring.HELPER_GRACE),
                                context.limits());
        if (!ended) {
            notices.notice(
                    Notice.warning(StartLines.PREFIX + "still running: a helper of " + container));
        } else {
            this.made.add(new Made.HelpersEnded());
        }
        notices.flush();
        if (unrecorded) {
            McpWiring.stop(context, container);
            containersGone(container, notices);
            // Made and gone again: what the start made for it goes as for one podman never made.
            forgetUnmade(container, notices);
        }
        return code;
    }

    /** Ends what a build of the task started, and says what is left. */
    private void containersGone(final String container, final StartNotices notices) {
        final String left = ContainerService.clean(context, container);
        if (left != null) {
            notices.notice(Notice.warning(StartLines.PREFIX + left));
            notices.flush();
        }
    }

    /**
     * What becomes of the task by itself once it is settled, or {@code null} for one that does not
     * end so, and for a prompt task none of whose runs began: no agent of it will ever have ended.
     */
    private @Nullable WhenSettled settling(final String container) {
        final TaskProfile profile =
                TaskProfile.readFrom(context.paths().tasks().containerState(container));
        if (profile == null
                || profile.mode() == TaskMode.UNATTENDED
                        && RunLimit.last(
                                        context.paths().tasks().containerState(container),
                                        java.time.Instant.MIN,
                                        waiter -> false)
                                == RunLimit.Last.NONE) {
            return null;
        }
        return profile.whenSettled();
    }

    private int cleanUpRecorded(String container, int code, boolean keep, StartNotices notices) {

        // Only the container it recorded is the start's: one of the same name it never made is
        // somebody else's, and stopping or removing it by name destroyed what was not Porelo's. A
        // start that failed trusts only the id its own create gave back: the record on disk is the
        // name's, and a start of the same name racing this one wrote its own there.
        final boolean ownStart = launching() && !handedOver();
        final String onDisk = context.recordedId(container);
        final String recorded = ownStart ? createdId() : onDisk;
        if (ownStart && recorded == null && onDisk != null) {
            // A record of a container podman no longer knows names nothing: left, it named a task
            // that was gone. One of a live container is another start's and stays.
            try {
                new TaskReservations(context).forgetGone(container, onDisk);
            } catch (java.io.IOException | org.fuin.porelo.core.process.CommandException ex) {
                TaskLaunch.warn(
                        notices,
                        StartLines.PREFIX
                                + "could not forget the record of "
                                + container
                                + ": "
                                + ex);
            }
        }
        if (ownStart
                && recorded == null
                && onDisk != null
                && context.containers().stateOf(onDisk)
                        != org.fuin.porelo.runtime.container.ContainerState.ABSENT) {
            // Another start's task holds the name: nothing of it is this start's to stop or
            // forget, its helpers and its state least of all. What this start made before its
            // create is still its own, a broker first: ended by the handles it holds, since the
            // pid files in the name's directory may name the other start's helpers by now.
            for (final ProcessHandle helper : ownHelpers()) {
                org.fuin.porelo.wire.HelperPid.end(
                        helper,
                        context.limits().machines(GateWiring.HELPER_GRACE),
                        context.limits());
            }
            return code;
        }
        final org.fuin.porelo.runtime.container.ContainerState found =
                recorded == null
                        ? org.fuin.porelo.runtime.container.ContainerState.ABSENT
                        : context.containers().stateOf(recorded);
        final boolean exists = found != org.fuin.porelo.runtime.container.ContainerState.ABSENT;
        boolean unmade = false;
        // A task that read its whole project wrote nothing anybody can take back, so its end asks
        // nothing about work. It is kept as any task is, for its Result: removed at its end, a
        // discussion's idea went with it. Asked of the task too: one brought back by its name
        // alone was made to read all the same.
        final boolean reading = port.reads(container);
        final boolean kept = keep;
        // A run its limit ended is kept as a failed one is, with its log, whatever it read: its
        // removal took the log that says why it never ended. By its code and its record both: a
        // record a later session never cleared is no end of that session.
        final boolean limited =
                code == TaskLaunch.TIMED_OUT
                        && RunLimit.endedBy(context.paths().tasks().containerState(container))
                                != null;

        final boolean refused =
                code != 0 && exists && (port.discarding() || removing) && !handedOver();
        final boolean judged = !ownStart && !refused && exists && !limited;
        if (judged && SettledWatch.unreadable(context, container)) {
            // It may be one that ends by itself, whose comments a removal would delete unsent.
            notices.notice(
                    Notice.warning(
                            StartLines.PREFIX
                                    + container
                                    + " is kept running, since the record of its start does not"
                                    + " read; end it with 'porelo task stop "
                                    + container
                                    + "'"));
            notices.flush();
            return code;
        }
        final WhenSettled settling = judged ? settling(container) : null;
        if (settling != null) {
            // Its comments may still wait for a person or for the forge, and a removal deletes
            // them: the daemon ends it once nothing of it is left.
            notices.notice(
                    Notice.said(
                            "kept      "
                                    + container
                                    + " - porelod "
                                    + (settling == WhenSettled.REMOVE && code == 0
                                            ? "removes"
                                            : "stops")
                                    + " it once nothing of it is held or waiting"));
            notices.flush();
            return code;
        }

        if (refused) {
            // Refused before anybody worked in it, and before it was recorded as one to bring
            // back: kept, the next start resumed it without what it was refused for.
            heldNothing(container);
            final TaskControl.Stopped removed =
                    new TaskControl(context).remove(container, false, true);
            if (!cleanedBy(removed, notices)) return code;
            keepRemoved(removed);
            notices.notice(
                    Notice.said(
                            "removed   "
                                    + container
                                    + " - it was refused before it was handed on"));
            notices.flush();
        } else if (code != 0 && exists && !kept && (!reading || limited)) {
            if (!handedOver()) {
                // Kept to be started again, which brings back what is recorded: a start that failed
                // had recorded none of what it started for it, and it came back without them.
                port.writeResumeRecord(container, notices);
                // Saved before the stop, which saves only a container that ran: one podman made
                // but never started, or that ended at once, kept its profile and its caller's key
                // in the runtime directory alone, and a reboot lost the key its caller finds it by.
                new TaskState(context).save(container);
            }
            final TaskControl.Stopped held = new TaskControl(context).stop(container);
            if (!cleanedBy(held, notices)) return failedIfZero(code);
            if (!handedOver()) {
                heldNothing(container);
            }
            notices.notice(
                    Notice.said(
                            "kept      "
                                    + container
                                    + (limited
                                            ? " - its time limit passed, so nothing was removed"
                                            : " - it failed, so nothing was removed")));
            if (held.work() != null) {
                notices.notice(Notice.said("          it holds " + held.work()));
            }
            notices.notice(
                    Notice.said(
                            "          look with 'porelo task list', go back in with"
                                    + " 'porelo task attach "
                                    + container
                                    + "'"));
            notices.notice(Notice.said("          - which offers to start it again -"));
            notices.notice(
                    Notice.said("          discard with 'porelo task remove " + container + "'"));
            notices.flush();
        } else if (!kept) {
            // The same question 'task remove' asks before it removes anything. A workspace is in
            // the container's own writable layer, so this remove destroys it - and asking there but
            // not here was the difference between refusing to discard unreviewed work and
            // discarding it because somebody typed 'exit'. Asked while the container runs, which it
            // still does: the shell was an exec beside 'sleep infinity'; of one stopped meanwhile
            // its note is read. An answer nobody could read is never "nothing held". Not asked of
            // a task that only read: whatever it wrote is nothing it can hand on.
            final org.fuin.porelo.app.model.UnhandedWork.Held held =
                    !reading && exists ? new TaskControl(context).held(container, found) : null;
            if (held == null || held.readable() && !held.anything()) {
                // The ordinary ending, as 'task remove' ends a task: the container, and its account
                // in the project's conversations, its tokens and its mailbox with it. Removed with
                // the container alone, the account stayed at the transport, and a prune later
                // forgot the only credential that could retire it.
                if (recorded != null) {
                    final TaskControl.Stopped removed =
                            new TaskControl(context).removeAtEnd(container);
                    if (!cleanedBy(removed, notices)) return failedIfZero(code);
                    if (removed.resultNotKept()) {
                        // Stopped, as every task that is kept with nobody watching it.
                        final TaskControl.Stopped stopped =
                                new TaskControl(context).stop(container);
                        if (!cleanedBy(stopped, notices)) return failedIfZero(code);
                        notices.notice(
                                Notice.said("kept      " + container + " - " + removed.why()));
                        notices.notice(
                                Notice.said(
                                        "          'porelo task remove "
                                                + container
                                                + " --force' removes it, and its result is lost"));
                        notices.flush();
                    } else {
                        keepRemoved(removed);
                    }
                } else {
                    unmade = true;
                }
            } else {
                // Said before the stop: a runtime that does not answer fails that too, and only the
                // failed stop would be read.
                notices.notice(
                        Notice.said(
                                "kept      "
                                        + container
                                        + (held.readable()
                                                ? " - it holds "
                                                        + held.phrase()
                                                        + " that never reached the gate"
                                                : " - what it holds could not be read, so nothing"
                                                        + " was removed")));
                // Stopped rather than left up, for the reason the failed branch is: a task nobody
                // is watching that still holds a firewall, a gate and a credential proxy is not
                // kept, it is abandoned.
                final TaskControl.Stopped stopped = new TaskControl(context).stop(container);
                if (!cleanedBy(stopped, notices)) return failedIfZero(code);
                notices.notice(
                        Notice.said(
                                "          go back in with 'porelo task attach "
                                        + container
                                        + "',"
                                        + " which offers to start it again,"));
                notices.notice(
                        Notice.said(
                                "          push it with 'porelo task remove "
                                        + container
                                        + " --rescue'"
                                        + " while it runs,"));
                notices.notice(
                        Notice.said(
                                "          or discard it with 'porelo task remove "
                                        + container
                                        + " --force'"));
                notices.flush();
            }
        }
        if (kept && reading && exists) {
            // Stopped, never left running: one left up after its session held its project's trees
            // with nobody watching.
            final TaskControl.Stopped stopped = new TaskControl(context).stop(container);
            if (!cleanedBy(stopped, notices)) return failedIfZero(code);
            notices.notice(
                    Notice.said("kept      " + container + " - it only read, and is stopped"));
            notices.notice(
                    Notice.said("          remove it with 'porelo task remove " + container + "'"));
            notices.flush();
        }
        if (recorded == null) {
            // Nothing it made runs, whatever of that name does: its helpers are all that is left.
            TaskLifecycle.stopHelpers(context.paths().tasks().containerState(container));
            // And the daemon socket opened for its MCP endpoint, which no stop of a container
            // closes when there is none.
            McpWiring.stop(context, container);
            containersGone(container, notices);
        } else if (TaskLaunch.reapOrphans(context, container)
                == org.fuin.porelo.runtime.container.RunAnswer.UNANSWERED) {
            // Kept with their pid files: the container may still run, and a later stop reaps them.
            port.cleanUpFailed();
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX
                            + "still running: the helpers of "
                            + container
                            + ", since "
                            + TaskControl.UNASKED);
            return failedIfZero(code);
        }
        if (unmade) {
            // After the reaping, which finds the helpers by the pid files in its state.
            forgetUnmade(container, notices);
        }
        return code;
    }
}
