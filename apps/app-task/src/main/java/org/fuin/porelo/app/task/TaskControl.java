package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.model.UnhandedWork;
import org.fuin.porelo.app.taskstate.HostDirectories.HostDirectoryRefused;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.runtime.container.ContainerState;
import org.jspecify.annotations.Nullable;

/**
 * Stopping and resuming a task, decided once for every caller.
 *
 * <p>The CLI renders what these return and the daemon serializes it, the way both already share
 * {@link TaskInventory}. The CLI and the interface have to reach identical behavior through the
 * same calls, and these two operations are where a second implementation would hurt most: they
 * refuse things. A refusal that exists in one caller and not the other is a task removed with work
 * in it.
 *
 * <p>Nothing here prints. What happened is returned, including the parts that read as failures, so
 * that a caller with no terminal can act on them.
 */
public final class TaskControl {

    /** What became of the request. */
    public enum Outcome {

        /** The name is not one Porelo created, so this refused to touch it. */
        NOT_A_TASK,

        /** There is no such task; stopping something already gone is not an error. */
        NOTHING_TO_STOP,

        /** Stopped, and removed when that was asked for. */
        STOPPED,

        /** Removal refused: the workspace holds work that reached nothing else. */
        HOLDS_WORK,

        /** Removal refused: it is stopped and nothing recorded what it holds. */
        NOTHING_KNOWS,

        /** Rescue refused: the task is stopped, so nothing can push from it. */
        RESCUE_NEEDS_IT_RUNNING,

        /** Rescue attempted and the work did not arrive; nothing was removed. */
        RESCUE_FAILED,

        /** Removed: the container is gone and its helpers were already down. */
        REMOVED,

        /**
         * Removal refused: the task is running.
         *
         * <p>Stopping ends an agent's session and removing destroys its work. Somebody who asked
         * for the second did not ask for the first, and until these were two verbs they could not
         * say so - {@code stop --purge} did both whatever the task was doing.
         */
        STILL_RUNNING,

        /** Started again, with the workspace it had. */
        RESUMED,

        /**
         * Not started: the message filter is being taken out of this installation; the task is as
         * it was, and comes back once that removal has ended.
         */
        FILTER_BEING_TAKEN_OUT,

        /**
         * Not started: this host's forge is being taken out; the task is as it was, and comes back
         * once that removal has ended.
         */
        FORGE_BEING_TAKEN_OUT,

        /**
         * Not started: gVisor, which the task runs under, is being taken out; the task is as it
         * was, and comes back once gVisor is installed again.
         */
        GVISOR_BEING_TAKEN_OUT,

        /**
         * Not started: whether a part of the installation the task needs is being taken out could
         * not be checked; the task is as it was.
         */
        FEATURES_UNCHECKED,

        /** Not started: what its last run left could not be kept; the task is as it was. */
        LAST_RUN_NOT_KEPT,

        /** Not started: its last run ended just now and how cannot be read yet. */
        LAST_RUN_JUST_ENDED,

        /**
         * Not started: the person's memory bound on this host leaves too little free for it; the
         * task is as it was, and comes back once enough is free.
         */
        MEMORY_SHORT,

        /** Already up, so there was nothing to resume. */
        ALREADY_RUNNING,

        /** No container of that name to resume. */
        NO_CONTAINER,

        /** The runtime could not be asked; the task is as it was. */
        RUNTIME_UNREACHABLE,

        /**
         * Not started: this machine's container runtime cannot start a stopped container again as
         * the same container; the task is as it was.
         */
        RESTART_UNSUPPORTED,

        /**
         * Not started: this machine's container runtime does not keep every protection Porelo
         * counts on for a task, or lacks the role through which a task's run is entered, each one
         * missing named; the task is as it was.
         */
        GUARANTEE_MISSING,

        /**
         * Not started, or stopped again before its agent ran: the directory of this host the task
         * was made with is gone, is another one, or may not be mounted any more.
         */
        HOST_DIRECTORY_REFUSED,

        /**
         * Not started: a person's credential record the task was lent can no longer be lent as it
         * was, each one named with what to run; the task is as it was.
         */
        LOAN_REFUSED,

        /** Resumed, but the task recorded no helpers for this version to start. */
        NO_HELPERS_RECORDED,

        /** The container came up but not every helper did. */
        HELPERS_INCOMPLETE,

        /**
         * The task was started before this machine restarted, so it cannot be started again.
         *
         * <p>Its state directory is under {@code $XDG_RUNTIME_DIR}, which the system clears when
         * the user's last session ends - and the container bind-mounts its screen file from inside
         * it. podman refuses to start a container whose mount source is gone, with a message about
         * {@code crun} and a path, which says nothing about what happened or what to do. The
         * workspace is still in the container and can be copied out.
         */
        PREDATES_RESTART,

        /**
         * A reboot emptied its runtime directory, its state was saved, and bringing it back needs
         * its two tokens from the vault, which is locked. Unlocking it and starting again brings it
         * back.
         */
        NEEDS_VAULT,

        /**
         * A reboot emptied its runtime directory, and its tokens were never kept - the vault was
         * locked or absent when it started - so the container's credentials cannot be matched
         * again.
         */
        TOKENS_NOT_KEPT,

        /**
         * A resume failed and could not take itself back: a helper or the container it started may
         * still run.
         */
        NOT_TAKEN_BACK,

        /**
         * A probe from inside the task reached what its network block must keep out, so it was
         * stopped with its helpers; its workspace and records are kept.
         */
        BLOCK_OPEN,

        /**
         * A probe from inside the task could not show its network block holding, so it was stopped
         * with its helpers; its workspace and records are kept.
         */
        BLOCK_UNREADABLE,

        /**
         * A probe from inside a task that was running already could not show its network block
         * holding, so no new session was made in it; the task, its helpers and any session in it go
         * on.
         */
        BLOCK_UNREADABLE_KEPT,

        /**
         * The egress rules loaded in the task are not the ones its start recorded, or could not be
         * compared with them, so it was stopped with its helpers; its workspace and records are
         * kept.
         */
        EGRESS_RULES_DIFFER
    }

    /** How a removal refused because the runtime could not say whether the task runs begins. */
    static final String UNASKED = "whether it still runs could not be asked of the runtime";

    /** How the detail of a removal begins that is refused for the sake of the task's result. */
    static final String RESULT_NOT_KEPT =
            "its result could not be fetched, and is only in the task: ";

    /**
     * What stopping a task did.
     *
     * @param outcome What became of the request.
     * @param work What the workspace holds that never reached the gate, or {@code null}.
     * @param rescuedRef Ref the work was pushed to, or {@code null} when none was.
     * @param removed Whether the container was removed as well as stopped.
     * @param helpers How many helpers were running when this started.
     * @param surviving Containers and helpers that survived, named as container or pid and command.
     * @param state The task's state directory, or {@code null} once it was removed.
     * @param detail Why a rescue could not happen, or what is still running, or {@code null}. A
     *     rescue has three cases with three different fixes: a task with no gate ref, one that
     *     pushes straight to its upstream, and a push that did not arrive.
     * @param discarded How many paths the container had that its image did not - what the agent
     *     installed inside it - counted only when it was removed, because that is when they stopped
     *     existing. Zero otherwise, and {@code null} for a removal whose runtime could not count
     *     them.
     * @param unrecorded Why the end of the task's work record could not be written, or {@code null}
     *     when it was, or none had to be.
     */
    public record Stopped(
            Outcome outcome,
            @Nullable String work,
            @Nullable String rescuedRef,
            boolean removed,
            int helpers,
            List<String> surviving,
            @Nullable Path state,
            @Nullable String detail,
            @Nullable Long discarded,
            @Nullable String unrecorded) {

        /**
         * Tells a removal refused because the runtime could not say whether the task still runs:
         * nothing was changed, and nothing but asking again settles it.
         *
         * @return Whether that is why it was refused.
         */
        public boolean unasked() {
            return outcome == Outcome.NOTHING_KNOWS && detail != null && detail.startsWith(UNASKED);
        }

        /**
         * Tells a removal refused because the only copy of the task's result would go with it.
         *
         * @return Whether that is why it was refused.
         */
        public boolean resultNotKept() {
            return outcome == Outcome.NOTHING_KNOWS
                    && detail != null
                    && detail.startsWith(RESULT_NOT_KEPT);
        }

        /**
         * @return Whether nothing is left running that should not be; says nothing of the work
         *     record, which {@link #recorded()} does.
         */
        public boolean clean() {
            return surviving.isEmpty();
        }

        /**
         * @return Whether the end of the task's work record was written, or none had to be: false
         *     only for a stop whose end could not be written, which {@code unrecorded} says why.
         */
        public boolean recorded() {
            return unrecorded == null;
        }

        /**
         * Says why the task was not removed, for a caller that lists it: never {@code null}, as not
         * every outcome carries a detail.
         *
         * @return Why, in words.
         */
        public String why() {
            if (detail != null) return detail;
            return switch (outcome) {
                case NOT_A_TASK -> "nothing here records it as a task Porelo created";
                case NOTHING_TO_STOP -> "there is no such task";
                case STILL_RUNNING -> "it is running";
                case NOTHING_KNOWS -> "it is stopped and nothing recorded what it holds";
                case HOLDS_WORK -> "it holds " + work + " that never reached the gate";
                default -> outcome.name().toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
            };
        }

        /** A result whose end write did not fail. */
        public Stopped(
                Outcome outcome,
                @Nullable String work,
                @Nullable String rescuedRef,
                boolean removed,
                int helpers,
                List<String> surviving,
                @Nullable Path state,
                @Nullable String detail,
                long discarded) {
            this(
                    outcome,
                    work,
                    rescuedRef,
                    removed,
                    helpers,
                    surviving,
                    state,
                    detail,
                    discarded,
                    null);
        }
    }

    /**
     * What resuming a task did.
     *
     * @param outcome What became of the request.
     * @param started How many helpers are up.
     * @param recorded How many the task recorded.
     * @param imageDrift The image name when it has been rebuilt since, otherwise {@code null}.
     * @param state The task's state directory, or {@code null} when it has none.
     * @param problems What could not be started, empty when everything did.
     * @param directory Why the task's directory of this host refused it, or {@code null}.
     */
    public record Resumed(
            Outcome outcome,
            int started,
            int recorded,
            @Nullable String imageDrift,
            @Nullable Path state,
            List<String> problems,
            boolean restored,
            String refreshed,
            @Nullable HostDirectoryRefused directory) {

        /**
         * Constructor for a resume no directory of this host refused.
         *
         * @param outcome What became of the request.
         * @param started How many helpers were started.
         * @param recorded How many were recorded.
         * @param imageDrift The image rebuilt since the task started, or {@code null}.
         * @param state The task's state directory, or {@code null}.
         * @param problems What went wrong.
         * @param restored Whether what a restart took was restored.
         * @param refreshed What was brought in from the task's source.
         */
        public Resumed(
                Outcome outcome,
                int started,
                int recorded,
                @Nullable String imageDrift,
                @Nullable Path state,
                List<String> problems,
                boolean restored,
                String refreshed) {
            this(
                    outcome,
                    started,
                    recorded,
                    imageDrift,
                    state,
                    problems,
                    restored,
                    refreshed,
                    null);
        }

        /**
         * Constructor for a resume that brought nothing in from the task's source.
         *
         * @param outcome What became of the request.
         * @param started How many helpers were started.
         * @param recorded How many were recorded.
         * @param imageDrift The image rebuilt since the task started, or {@code null}.
         * @param state The task's state directory, or {@code null}.
         * @param problems What went wrong.
         * @param restored Whether what a restart took was restored.
         */
        public Resumed(
                Outcome outcome,
                int started,
                int recorded,
                @Nullable String imageDrift,
                @Nullable Path state,
                List<String> problems,
                boolean restored) {
            this(outcome, started, recorded, imageDrift, state, problems, restored, "");
        }

        /**
         * Constructor for a resume that found its runtime directory where it left it.
         *
         * @param outcome What became of the request.
         * @param started How many helpers were started.
         * @param recorded How many were recorded.
         * @param imageDrift The image rebuilt since the task started, or {@code null}.
         * @param state The task's state directory, or {@code null}.
         * @param problems What went wrong.
         */
        public Resumed(
                Outcome outcome,
                int started,
                int recorded,
                @Nullable String imageDrift,
                @Nullable Path state,
                List<String> problems) {
            this(outcome, started, recorded, imageDrift, state, problems, false);
        }
    }

    private final PoreloContext context;

    /** The host a removal tells; another one only in a test. */
    java.util.function.Function<PoreloContext, HostPerson> hosts = HostPerson::new;

    /**
     * Constructor with the context to act through.
     *
     * @param context Where podman and the paths come from.
     */
    public TaskControl(PoreloContext context) {
        this.context = context;
    }

    /** How long a removal waits for its container to go; {@link TaskStopper#REMOVAL_WAIT}. */
    public static final java.time.Duration REMOVAL_WAIT = TaskStopper.REMOVAL_WAIT;

    /**
     * Built per call, so the {@link #hosts} a stop or a removal tells is the one set when it runs.
     */
    private TaskStopper stopper() {
        return new TaskStopper(context, hosts);
    }

    /** Built per call, as {@link #stopper()} is: this holds nothing but its context. */
    private TaskResumer resumer() {
        return new TaskResumer(context);
    }

    /**
     * Stops a task and the helpers beside it, keeping everything it holds.
     *
     * @param container Container name.
     * @return What happened.
     */
    public Stopped stop(String container) {
        return stopper().stop(container);
    }

    /**
     * Stops a task as {@link #stop(String)} does, and calls off a start of it this process serves
     * first: for whoever asks for the stop, never for what stops a task by itself.
     *
     * @param container Container name.
     * @param ended Told what happened to the task itself, before another start can take its name;
     *     not told when another start has it by now, or nothing was left to stop.
     * @return What happened.
     */
    public Stopped stopStarting(String container, java.util.function.Consumer<Stopped> ended) {
        return stopper().stopStarting(container, ended);
    }

    /**
     * Stops a task as {@link #stop(String)} does, and does {@code first} just before, only when
     * this stop is the one that stops it running; see {@link TaskStopper#stopRunning}.
     *
     * @param container Container name.
     * @param first What is done just before the container is stopped.
     * @return What happened.
     */
    Stopped stopRunning(String container, Runnable first) {
        return stopper().stopRunning(container, first);
    }

    /**
     * Removes a task: its container, its state, and the workspace inside it; see {@link
     * TaskStopper#remove}.
     *
     * @param container Container name.
     * @param rescue Push what the workspace holds to a ref of its own first.
     * @param force Stop it if it runs, and discard work that never reached the gate.
     * @return What happened.
     */
    public Stopped remove(String container, boolean rescue, boolean force) {
        return stopper().remove(container, rescue, force);
    }

    /**
     * Removes a task at its end, where nobody is asked: as {@link #remove} with force, but refused
     * where the only copy of its result would go with it.
     *
     * @param container Container name.
     * @return What happened.
     */
    Stopped removeAtEnd(String container) {
        return new TaskStopper(context, hosts, false).remove(container, false, true);
    }

    /**
     * Says why removing a task needs force, changing nothing.
     *
     * @param container Container name.
     * @return The answer a removal without force would give, or {@code null} when it would remove
     *     the task.
     */
    public @Nullable Stopped needsForce(String container) {
        return stopper().needsForce(container);
    }

    /**
     * Stops a task whose state a bulk stop already read, under the reservation it holds.
     *
     * @param container Container name.
     * @param before Its state in the bulk stop's runtime snapshot.
     * @return What happened.
     */
    public Stopped stop(String container, ContainerState before) {
        return stopper().stop(container, before);
    }

    /**
     * Describes what the agent has done and not handed back; see {@link TaskStopper#heldBy}.
     *
     * @param container Container name.
     * @return What is held.
     */
    public UnhandedWork.Held heldBy(String container) {
        return stopper().heldBy(container);
    }

    /** What a task holds, as {@link TaskStopper#held} reads it. */
    UnhandedWork.Held held(
            final String container, final org.fuin.porelo.runtime.container.ContainerState state) {
        return stopper().held(container, state);
    }

    /**
     * Starts a stopped task again, with the workspace it already has; see {@link
     * TaskResumer#resume}.
     *
     * @param container Container name.
     * @return What happened.
     */
    public Resumed resume(String container) {
        return resumer().resume(container);
    }

    /**
     * Returns whether the project's image has been rebuilt since this task was created; see {@link
     * TaskResumer#imageDrift}.
     *
     * @param container Container name.
     * @return The image name when it has drifted, otherwise {@code null}.
     */
    public @Nullable String imageDrift(String container) {
        return resumer().imageDrift(container);
    }

    /**
     * Opens again the MCP daemon socket of every task whose porelo-mcp still runs; see {@link
     * TaskResumer#reopenMcpSockets}.
     *
     * @param opener Opens a socket, with the daemon's checks.
     * @return One line per task acted on, its name first.
     */
    public List<String> reopenMcpSockets(McpDaemonSockets.Opener opener) {
        return resumer().reopenMcpSockets(opener);
    }

    /**
     * Whether a task a restart took down lost a token its saved helpers need; see {@link
     * TaskResumer#tokensLost}.
     *
     * @param saved The helpers its start saved.
     * @param tokens What the vault kept for it.
     * @return {@code true} when its gate or its vault proxy would start without its token.
     */
    static boolean tokensLost(TaskHelpers saved, TaskSecrets.Tokens tokens) {
        return TaskResumer.tokensLost(saved, tokens);
    }

    /**
     * Sets the gate's command line to whether the build watch comes back; see {@link
     * TaskResumer#buildsWatched}.
     *
     * @param recorded The helpers a resume starts.
     * @return The same, with the gate's command line set to match.
     */
    static TaskHelpers buildsWatched(TaskHelpers recorded) {
        return TaskResumer.buildsWatched(recorded);
    }

    /**
     * Gives the gate its token back; see {@link TaskResumer#withGateToken}.
     *
     * @param state The task's state directory, its record restored.
     * @param token The gate token, or {@code null} for a task without a gate.
     * @return The record to start from.
     * @throws IOException If the record cannot be written.
     */
    public static TaskHelpers withGateToken(Path state, @Nullable String token) throws IOException {
        return TaskResumer.withGateToken(state, token);
    }

    /** What labelling a task did. */
    public enum Labelled {

        /** The caption was written down. */
        LABELLED,

        /** The caption was removed, because it was blank or absent. */
        CLEARED,

        /** No such task, or its state directory is gone. */
        NOT_A_TASK,

        /** It exists but recorded nothing about itself - started by an older Porelo. */
        NOT_RECORDED,

        /** The profile could not be written. */
        FAILED
    }

    /**
     * Gives a task a changeable caption, beside the name that identifies it.
     *
     * <p><strong>Nothing about the identity moves.</strong> The container keeps its name, the gate
     * keeps its ref, the workspace and the logs stay where they are. A rename would have to move
     * all four - including a ref that may have unreviewed pushes behind it - which is why what was
     * asked for is a caption and not a rename.
     *
     * <p>Written into the task's own profile, so it survives a resume and outlives the container,
     * and so it is exactly as durable as the mode and the prompt beside it.
     *
     * @param container Container name.
     * @param caption The caption, or {@code null} / blank to remove one.
     * @return What happened.
     */
    public Labelled label(String container, @Nullable String caption) {

        if (!ContainerName.isTask(container)) {
            return Labelled.NOT_A_TASK;
        }
        final Path state = context.paths().tasks().containerState(container);
        if (!Files.isDirectory(state)) {
            return Labelled.NOT_A_TASK;
        }
        final org.fuin.porelo.wire.TaskProfile profile =
                org.fuin.porelo.wire.TaskProfile.readFrom(state);
        if (profile == null) {
            // Nothing to change without inventing the rest of the profile, and a profile invented
            // here would claim a mode and a start time nobody recorded.
            return Labelled.NOT_RECORDED;
        }
        try {
            profile.withLabel(caption).writeTo(state);
            new TaskState(context).save(container);
        } catch (java.io.IOException ex) {
            return Labelled.FAILED;
        }
        return caption == null || caption.isBlank() ? Labelled.CLEARED : Labelled.LABELLED;
    }
}
