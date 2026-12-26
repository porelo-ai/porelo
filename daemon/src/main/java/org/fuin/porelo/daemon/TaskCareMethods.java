package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.TaskRequestMapper.on;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.RuntimeRole;
import org.fuin.porelo.app.model.UnhandedWork;
import org.fuin.porelo.app.task.Preparation;
import org.fuin.porelo.app.task.ProjectTaking;
import org.fuin.porelo.app.task.StartsHolds;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.task.TaskImageSettings;
import org.fuin.porelo.app.task.TaskPanic;
import org.fuin.porelo.app.task.TaskRefresh;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.NoSuchTask;
import org.fuin.porelo.contracts.daemon.common.NotAllowed;
import org.fuin.porelo.contracts.daemon.taskcare.ImageSettingsAnswer;
import org.fuin.porelo.contracts.daemon.taskcare.ImageSettingsRequest;
import org.fuin.porelo.contracts.daemon.taskcare.LabelAnswer;
import org.fuin.porelo.contracts.daemon.taskcare.LabelRequest;
import org.fuin.porelo.contracts.daemon.taskcare.LiftStartsHoldAnswer;
import org.fuin.porelo.contracts.daemon.taskcare.LiftStartsHoldRequest;
import org.fuin.porelo.contracts.daemon.taskcare.NotHeld;
import org.fuin.porelo.contracts.daemon.taskcare.NotLiftable;
import org.fuin.porelo.contracts.daemon.taskcare.Operation;
import org.fuin.porelo.contracts.daemon.taskcare.PanicAnswer;
import org.fuin.porelo.contracts.daemon.taskcare.PanicRequest;
import org.fuin.porelo.contracts.daemon.taskcare.PanickedTask;
import org.fuin.porelo.contracts.daemon.taskcare.PrepareAnswer;
import org.fuin.porelo.contracts.daemon.taskcare.PrepareRequest;
import org.fuin.porelo.contracts.daemon.taskcare.RefreshTaskAnswer;
import org.fuin.porelo.contracts.daemon.taskcare.RefreshTaskRequest;
import org.fuin.porelo.contracts.daemon.taskcare.TaskCareRoutes;
import org.fuin.porelo.contracts.daemon.taskcare.TaskCareServer;
import org.fuin.porelo.contracts.daemon.taskcare.UnknownRebuild;
import org.fuin.porelo.contracts.daemon.taskcare.WorkHeldAnswer;
import org.fuin.porelo.contracts.daemon.taskcare.WorkHeldRequest;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.runtime.NotATaskException;
import org.fuin.porelo.runtime.container.Rebuild;
import org.jspecify.annotations.Nullable;

/**
 * Serves the contract of a task's care: its image prepared and its settings read, its refresh,
 * label and held work, the panic that stops every task, and the lift of a hold on starts.
 */
final class TaskCareMethods implements TaskCareServer {

    private final PoreloContext context;

    private final TaskControl control;

    private final Runnable afterLift;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param control The daemon's one task control.
     * @param afterLift Starts a pass that brings back what a restart's lift listed, without waiting
     *     for it; the start's own, which does nothing on a task's socket.
     */
    TaskCareMethods(
            final PoreloContext context, final TaskControl control, final Runnable afterLift) {
        this.context = context;
        this.control = control;
        this.afterLift = afterLift;
    }

    /**
     * Adds this contract to a socket's.
     *
     * @param contracts The socket's contracts.
     * @param server What serves it.
     */
    static void add(final DaemonContracts contracts, final TaskCareMethods server) {
        contracts.<Operation>add(
                guard -> TaskCareRoutes.of(server, TaskCareMethods::allowed, guard));
    }

    /** Whom each call answers. */
    private static Allowed allowed(final Operation operation) {
        return switch (operation) {
            case IMAGE_SETTINGS, WORK_HELD -> Allowed.OWNER_OR_TASK;
            case LABEL, LIFT_STARTS_HOLD, PANIC, PREPARE, REFRESH_TASK -> Allowed.OWNER;
        };
    }

    @Override
    public void prepare(
            final Call<PrepareRequest> call, final Answers<? super PrepareAnswer> answers)
            throws IOException {
        final PrepareRequest request = call.request();
        final Rebuild rebuild = rebuild(request.rebuild());
        final StringWriter collected = new StringWriter();
        // Streamed as it happens, for the same reason Start is: a build takes minutes.
        final PrintWriter sink =
                answers.streaming()
                        ? new PrintWriter(
                                new AnswerLines(
                                        line ->
                                                answers.more(
                                                        PrepareAnswer.builder()
                                                                .line(line)
                                                                .build())),
                                true)
                        : new PrintWriter(collected, true);

        final String given = request.project();
        final String project = preparedName(context, given);
        if (project == null) {
            answers.last(
                    prepareRefused(
                            Preparation.Outcome.NO_SUCH_PROJECT,
                            rebuild,
                            "this machine reports no project at " + given));
            return;
        }
        if (context.images().isEmpty()) {
            // Asked before the project is taken: an organization's is cloned or fetched and
            // recorded there, for an image this runtime could never build.
            answers.last(
                    prepareRefused(
                            Preparation.Outcome.FAILED,
                            rebuild,
                            RuntimeRole.IMAGES.refusal("building a project's image")));
            return;
        }
        // As a start does: read anew, and nothing built on what the last start placed.
        final Path file;
        try {
            ProjectTaking.take(context, project);
            file = ProjectSource.require(context, project);
        } catch (final ProjectTaking.Refused ex) {
            answers.last(
                    prepareRefused(
                            Preparation.Outcome.FAILED,
                            rebuild,
                            ex.reason() + ": " + ex.getMessage()));
            return;
        } catch (final ProjectException ex) {
            answers.last(
                    prepareRefused(
                            Preparation.Outcome.NO_SUCH_PROJECT,
                            rebuild,
                            String.valueOf(ex.getMessage())));
            return;
        }
        final Preparation.Result result =
                Preparation.prepare(
                        context,
                        file,
                        agentNamed(request.agent()),
                        rebuild,
                        on(request.dryRun()),
                        sink);
        sink.flush();
        answers.last(
                PrepareAnswer.builder()
                        .outcome(result.outcome().name())
                        .image(result.image())
                        .rebuild(result.rebuild().name())
                        .output(
                                answers.streaming()
                                        ? List.of()
                                        : collected.toString().lines().toList())
                        .detail(result.detail())
                        .build());
    }

    /**
     * Reads how much to build again.
     *
     * <p>Refused rather than defaulted: silently doing the cheapest thing when somebody asked for
     * the most expensive is the failure this whole feature exists to avoid.
     */
    private static Rebuild rebuild(final @Nullable String asked) {
        if (asked == null || asked.isEmpty()) {
            return Rebuild.CACHED;
        }
        try {
            return Rebuild.valueOf(asked);
        } catch (final IllegalArgumentException ex) {
            throw new UnknownRebuild(asked);
        }
    }

    /** The agent an image is prepared for; a blank one names none. */
    private static @Nullable String agentNamed(final @Nullable String agent) {
        return agent == null || agent.isBlank() ? null : agent;
    }

    private static PrepareAnswer prepareRefused(
            final Preparation.Outcome outcome, final Rebuild rebuild, final String detail) {
        return PrepareAnswer.builder()
                .outcome(outcome.name())
                .image("")
                .rebuild(rebuild.name())
                .output(List.of())
                .detail(detail)
                .build();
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
        return ProjectSource.names(context).stream()
                .filter(name -> asked.equals(ProjectSource.resolve(context, name).file()))
                .findFirst()
                .orElse(null);
    }

    @Override
    public ImageSettingsAnswer imageSettings(final Call<ImageSettingsRequest> call) {
        final String task = call.request().task();
        if (!ContainerName.isTask(task)
                || context.containers().poreloTasks().stream()
                        .noneMatch(each -> each.name().equals(task))) {
            throw new NoSuchTask(task);
        }
        try {
            return TaskImageSettings.read(context, task);
        } catch (final NotATaskException ex) {
            // Named like a task, with no id recorded: no method acts on one of those.
            throw new NoSuchTask(task);
        }
    }

    @Override
    public RefreshTaskAnswer refreshTask(final Call<RefreshTaskRequest> call) throws IOException {
        final String task = call.request().task();
        final TaskRefresh.Result result = new TaskRefresh(context).refresh(task);
        if (result.outcome() == TaskRefresh.Outcome.NO_SUCH_TASK) {
            throw new NoSuchTask(task);
        }
        return RefreshTaskAnswer.builder()
                .outcome(result.outcome().name())
                .moved(result.moved())
                .detail(result.detail())
                .told(result.told())
                .build();
    }

    @Override
    public LabelAnswer label(final Call<LabelRequest> call) throws IOException {
        final LabelRequest request = call.request();
        // Through TaskControl, which is what the CLI drives too. A caption written by
        // one surface and invisible to the other would be worse than none.
        // One left out takes a caption away, as "" does.
        final String caption = request.label() == null ? "" : request.label();
        final TaskControl.Labelled outcome = control.label(request.task(), caption);
        return LabelAnswer.builder()
                .outcome(outcome.name())
                .label(outcome == TaskControl.Labelled.LABELLED ? caption.strip() : "")
                .build();
    }

    @Override
    public PanicAnswer panic(final Call<PanicRequest> call) throws IOException {
        // The same operation the CLI runs, not a faster one. Somebody reaches for this
        // when they do not know what is wrong, which is the worst moment for two
        // implementations of "stop everything" to differ - and it is why shelling out
        // to 'porelo panic' was never an acceptable answer for an interface.
        //
        // It stops and never removes: every workspace, log and unpushed commit
        // survives, and Start brings a task back with the work it had.
        final TaskPanic.Result result =
                new TaskPanic(context).panic(on(call.request().dryRun()), "daemon");
        final PanicAnswer.Builder answer =
                PanicAnswer.builder()
                        .tasks(result.tasks().stream().map(TaskCareMethods::panicked).toList())
                        .surviving(result.surviving())
                        .unrecorded(result.unrecorded())
                        .previewed(result.previewed())
                        .journalled(result.journalled());
        final StartsHolds.Hold hold = result.hold();
        if (hold != null) {
            answer.hold(TaskAnswers.startsHold(hold));
        }
        final String failed = result.holdFailed();
        if (failed != null) {
            answer.holdFailed(failed);
        }
        return answer.build();
    }

    private static PanickedTask panicked(final TaskPanic.Stopped stopped) {
        return PanickedTask.builder()
                .name(stopped.name())
                .helpers(stopped.helpers())
                .surviving(stopped.surviving())
                .build();
    }

    /** {@inheritDoc} The person's Go on, for this account alone. */
    @Override
    public LiftStartsHoldAnswer liftStartsHold(final Call<LiftStartsHoldRequest> call) {
        if (!(call.caller() instanceof Caller.Owner)) {
            // The person's word alone: a task's endpoint never offers it, and this says so again.
            throw new NotAllowed("LiftStartsHold is the person's alone");
        }
        final String kind = call.request().kind();
        final String id = call.request().id();
        final StartsHolds holds = new StartsHolds(context);
        final StartsHolds.Lifted lifted;
        try {
            lifted = holds.lift(kind, id, "the person, over the socket");
        } catch (final IOException ex) {
            throw new Failed("the lift could not be kept: " + ex.getMessage());
        }
        return switch (lifted) {
            case LIFTED -> {
                // A restart's lift brings back what the restart stopped; an emergency stop's
                // starts nothing it stopped.
                if (StartsHolds.RESTART.equals(kind)) {
                    call.afterAnswer(afterLift);
                }
                yield LiftStartsHoldAnswer.builder().listed(holds.listed()).build();
            }
            case NOT_HELD -> throw new NotHeld(kind, id);
            case NOT_LIFTABLE -> throw new NotLiftable(kind);
        };
    }

    @Override
    public WorkHeldAnswer workHeld(final Call<WorkHeldRequest> call) throws IOException {
        final String task = call.request().task();
        if (!ContainerName.isTask(task)) {
            // The same refusal as everywhere else that takes a container name: a name
            // Porelo did not create belongs to somebody else, and this one runs git
            // inside it.
            throw new NoSuchTask(task);
        }
        final boolean up =
                context.containers().poreloTasks().stream()
                        .anyMatch(each -> each.name().equals(task) && each.running());
        final UnhandedWork.Held held =
                up
                        ? new TaskControl(context).heldBy(task)
                        : UnhandedWork.read(context.paths().tasks().containerState(task));
        final WorkHeldAnswer.Builder answer =
                WorkHeldAnswer.builder()
                        .readable(held.readable())
                        .changedFiles(held.changedFiles())
                        .unpushedCommits(held.unpushedCommits());
        final String asOf = held.asOf();
        if (asOf != null) {
            answer.asOf(asOf);
        }
        return answer.build();
    }
}
