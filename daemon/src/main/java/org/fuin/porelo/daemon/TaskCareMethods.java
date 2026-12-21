package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.PoreloDaemon.StreamingWriter;
import static org.fuin.porelo.daemon.TaskRequestMapper.on;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.task.PrepareRequest;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.task.TaskPanic;
import org.fuin.porelo.app.task.TaskRequest;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * Registers and answers the methods of a task's care: its image prepared and its settings read, its
 * refresh, label and held work, the panic that stops every task, and the lift of a hold on starts.
 */
final class TaskCareMethods {

    private TaskCareMethods() {}

    /** Answers {@code Prepare}. */
    static void handlePrepare(
            PoreloContext context,
            PrepareRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final java.io.StringWriter collected = new java.io.StringWriter();
        // Streamed as it happens, for the same reason Start is: a build takes minutes.
        final PrintWriter sink =
                replies.streaming()
                        ? new PrintWriter(new StreamingWriter(replies), true)
                        : new PrintWriter(collected, true);

        final String asked = java.util.Objects.requireNonNullElse(request.rebuild(), "");
        final org.fuin.porelo.runtime.container.Rebuild rebuild;
        try {
            rebuild =
                    asked.isEmpty()
                            ? org.fuin.porelo.runtime.container.Rebuild.CACHED
                            : org.fuin.porelo.runtime.container.Rebuild.valueOf(asked);
        } catch (IllegalArgumentException ex) {
            // Refused rather than defaulted: silently doing the cheapest thing when
            // somebody asked for the most expensive is the failure this whole feature
            // exists to avoid.
            throw new VarlinkException(INTERFACE + ".UnknownRebuild", Map.of("rebuild", asked));
        }

        final String given = request.project();
        final String project = preparedName(context, given);
        if (project == null) {
            replies.last(
                    prepareRefused(
                            org.fuin.porelo.app.task.Preparation.Outcome.NO_SUCH_PROJECT,
                            rebuild,
                            "this machine reports no project at " + given));
            return;
        }
        if (context.images().isEmpty()) {
            // Asked before the project is taken: an organization's is cloned or fetched and
            // recorded there, for an image this runtime could never build.
            replies.last(
                    prepareRefused(
                            org.fuin.porelo.app.task.Preparation.Outcome.FAILED,
                            rebuild,
                            org.fuin.porelo.app.base.RuntimeRole.IMAGES.refusal(
                                    "building a project's image")));
            return;
        }
        // As a start does: read anew, and nothing built on what the last start placed.
        final Path file;
        try {
            org.fuin.porelo.app.task.ProjectTaking.take(context, project);
            file = org.fuin.porelo.app.model.ProjectSource.require(context, project);
        } catch (final org.fuin.porelo.app.task.ProjectTaking.Refused ex) {
            replies.last(
                    prepareRefused(
                            org.fuin.porelo.app.task.Preparation.Outcome.FAILED,
                            rebuild,
                            ex.reason() + ": " + ex.getMessage()));
            return;
        } catch (final org.fuin.porelo.core.project.ProjectException ex) {
            replies.last(
                    prepareRefused(
                            org.fuin.porelo.app.task.Preparation.Outcome.NO_SUCH_PROJECT,
                            rebuild,
                            String.valueOf(ex.getMessage())));
            return;
        }
        final org.fuin.porelo.app.task.Preparation.Result result =
                org.fuin.porelo.app.task.Preparation.prepare(
                        context, file, request.agent(), rebuild, on(request.dryRun()), sink);
        sink.flush();
        replies.last(
                Map.of(
                        "outcome",
                        result.outcome().name(),
                        "image",
                        result.image(),
                        "rebuild",
                        result.rebuild().name(),
                        "output",
                        replies.streaming() ? List.of() : collected.toString().lines().toList(),
                        "detail",
                        result.detail()));
    }

    /** Answers {@code ImageSettings}. */
    static void handleImageSettings(
            PoreloContext context,
            TaskRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final String task = request.task();
        if (!ContainerName.isTask(task)
                || context.containers().poreloTasks().stream()
                        .noneMatch(each -> each.name().equals(task))) {
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
        try {
            replies.last(org.fuin.porelo.app.task.TaskImageSettings.read(context, task));
        } catch (org.fuin.porelo.runtime.NotATaskException ex) {
            // Named like a task, with no id recorded: no method acts on one of those.
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
    }

    /**
     * The project a path this machine reports stands for, so that it is judged as its name is: a
     * path the daemon never handed out answers {@code null}, and anything else is taken as a name.
     */
    static @Nullable String preparedName(final PoreloContext context, final String project) {
        if (!project.startsWith("/")) {
            return project;
        }
        final Path asked = Path.of(project).normalize();
        return org.fuin.porelo.app.model.ProjectSource.names(context).stream()
                .filter(
                        name ->
                                asked.equals(
                                        org.fuin.porelo.app.model.ProjectSource.resolve(
                                                        context, name)
                                                .file()))
                .findFirst()
                .orElse(null);
    }

    static Map<String, Object> prepareRefused(
            final org.fuin.porelo.app.task.Preparation.Outcome outcome,
            final org.fuin.porelo.runtime.container.Rebuild rebuild,
            final String detail) {
        return Map.of(
                "outcome",
                outcome.name(),
                "image",
                "",
                "rebuild",
                rebuild.name(),
                "output",
                List.of(),
                "detail",
                detail);
    }

    /** Answers {@code RefreshTask}. */
    static void handleRefreshTask(
            PoreloContext context,
            org.fuin.porelo.app.task.TaskRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.app.task.TaskRefresh.Result result =
                new org.fuin.porelo.app.task.TaskRefresh(context).refresh(request.task());
        if (result.outcome() == org.fuin.porelo.app.task.TaskRefresh.Outcome.NO_SUCH_TASK) {
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", request.task()));
        }
        replies.last(result.asMap());
    }

    /** Answers {@code Label}. */
    static void handleLabel(
            TaskControl control,
            org.fuin.porelo.app.task.LabelRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // Through TaskControl, which is what the CLI drives too. A caption written by
        // one surface and invisible to the other would be worse than none.
        final String caption = request.caption();
        final TaskControl.Labelled outcome = control.label(request.task(), caption);
        replies.last(
                Map.of(
                        "outcome",
                        outcome.name(),
                        "label",
                        outcome == TaskControl.Labelled.LABELLED ? caption.strip() : ""));
    }

    /** Answers {@code Panic}. */
    static void handlePanic(
            PoreloContext context,
            org.fuin.porelo.app.task.PanicRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // The same operation the CLI runs, not a faster one. Somebody reaches for this
        // when they do not know what is wrong, which is the worst moment for two
        // implementations of "stop everything" to differ - and it is why shelling out
        // to 'porelo panic' was never an acceptable answer for an interface.
        //
        // It stops and never removes: every workspace, log and unpushed commit
        // survives, and Start brings a task back with the work it had.
        final TaskPanic.Result result =
                new TaskPanic(context).panic(request.previewOnly(), "daemon");
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("tasks", result.tasks().stream().map(TaskPanic.Stopped::asMap).toList());
        answer.put("surviving", result.surviving());
        answer.put("unrecorded", result.unrecorded());
        answer.put("previewed", result.previewed());
        answer.put("journalled", result.journalled());
        if (result.hold() != null) {
            answer.put("hold", result.hold().asMap());
        }
        if (result.holdFailed() != null) {
            answer.put("holdFailed", result.holdFailed());
        }
        replies.last(answer);
    }

    /**
     * Answers {@code LiftStartsHold}: the person's Go on, for this account alone.
     *
     * @param context The machine.
     * @param kind The hold's kind, as a List or Watch answered it.
     * @param id The hold's id, as a List or Watch answered it.
     * @param replies Where the answer goes.
     * @param caller Who asks: the person alone may lift a hold.
     * @throws java.io.IOException When the answer cannot be sent; a lift that cannot be kept is the
     *     contract's Failed.
     */
    static void handleLiftStartsHold(
            PoreloContext context,
            String kind,
            String id,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies,
            org.fuin.porelo.wire.varlink.Caller caller)
            throws java.io.IOException {
        handleLiftStartsHold(context, kind, id, replies, caller, () -> {});
    }

    /**
     * Answers {@code LiftStartsHold}, then starts bringing back what the lift listed.
     *
     * @param context The machine.
     * @param kind The hold's kind, as a List or Watch answered it.
     * @param id The hold's id, as a List or Watch answered it.
     * @param replies Where the answer goes.
     * @param caller Who asks: the person alone may lift a hold.
     * @param afterLift Starts a pass that brings the listed tasks back, without waiting for it;
     *     after a restart's lift alone.
     * @throws java.io.IOException When the answer cannot be sent; a lift that cannot be kept is the
     *     contract's Failed.
     */
    static void handleLiftStartsHold(
            PoreloContext context,
            String kind,
            String id,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies,
            org.fuin.porelo.wire.varlink.Caller caller,
            Runnable afterLift)
            throws java.io.IOException {
        if (!(caller instanceof org.fuin.porelo.wire.varlink.Caller.Owner)) {
            // The person's word alone: a task's endpoint never offers it, and this says so again.
            throw new VarlinkException(
                    INTERFACE + ".NotAllowed",
                    Map.of("message", "LiftStartsHold is the person's alone"));
        }
        final org.fuin.porelo.app.task.StartsHolds holds =
                new org.fuin.porelo.app.task.StartsHolds(context);
        final org.fuin.porelo.app.task.StartsHolds.Lifted lifted;
        try {
            lifted = holds.lift(kind, id, "the person, over the socket");
        } catch (java.io.IOException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of("message", "the lift could not be kept: " + ex.getMessage()));
        }
        switch (lifted) {
            case LIFTED -> {
                replies.last(Map.of("listed", holds.listed()));
                // A restart's lift brings back what the restart stopped; an emergency stop's
                // starts nothing it stopped.
                if (org.fuin.porelo.app.task.StartsHolds.RESTART.equals(kind)) {
                    afterLift.run();
                }
            }
            case NOT_HELD ->
                    throw new VarlinkException(
                            INTERFACE + ".NotHeld", Map.of("kind", kind, "id", id));
            case NOT_LIFTABLE ->
                    throw new VarlinkException(INTERFACE + ".NotLiftable", Map.of("kind", kind));
        }
    }

    /** Answers {@code WorkHeld}. */
    static void handleWorkHeld(
            PoreloContext context,
            org.fuin.porelo.app.task.TaskRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final String task = request.task();
        if (!ContainerName.isTask(task)) {
            // The same refusal as everywhere else that takes a container name: a name
            // Porelo did not create belongs to somebody else, and this one runs git
            // inside it.
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
        final boolean up =
                context.containers().poreloTasks().stream()
                        .anyMatch(each -> each.name().equals(task) && each.running());
        final org.fuin.porelo.app.model.UnhandedWork.Held held =
                up
                        ? new org.fuin.porelo.app.task.TaskControl(context).heldBy(task)
                        : org.fuin.porelo.app.model.UnhandedWork.read(
                                context.paths().tasks().containerState(task));
        final Map<String, Object> answer = new java.util.LinkedHashMap<>();
        answer.put("readable", Boolean.valueOf(held.readable()));
        answer.put("changedFiles", Integer.valueOf(held.changedFiles()));
        answer.put("unpushedCommits", Integer.valueOf(held.unpushedCommits()));
        if (held.asOf() != null) {
            answer.put("asOf", held.asOf());
        }
        replies.last(answer);
    }

    /**
     * Registers this function's methods.
     *
     * @param server Where.
     * @param context The machine.
     * @param control The daemon's one task control.
     * @param afterLift Starts a pass that brings back what a restart's lift listed, without waiting
     *     for it; the start's own, which does nothing on a task's socket.
     */
    static void register(
            VarlinkServer server, PoreloContext context, TaskControl control, Runnable afterLift) {
        TypedMethods.register(
                server,
                TaskRequests.PREPARE,
                Allowed.OWNER,
                (caller, request, replies) -> handlePrepare(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.IMAGE_SETTINGS,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleImageSettings(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.REFRESH_TASK,
                Allowed.OWNER,
                (caller, request, replies) -> handleRefreshTask(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.LABEL,
                Allowed.OWNER,
                (caller, request, replies) -> handleLabel(control, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.PANIC,
                Allowed.OWNER,
                (caller, request, replies) -> handlePanic(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.WORK_HELD,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleWorkHeld(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.LIFT_STARTS_HOLD,
                Allowed.OWNER,
                (caller, request, replies) ->
                        handleLiftStartsHold(
                                context, request.kind(), request.id(), replies, caller, afterLift));
    }
}
