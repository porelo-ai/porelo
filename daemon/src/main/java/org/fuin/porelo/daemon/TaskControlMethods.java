package org.fuin.porelo.daemon;

import java.io.IOException;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.contracts.daemon.taskcontrol.AgentsAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.AgentsRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.CanStartAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.CanStartRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.CheckoutPullRequestsAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.CheckoutPullRequestsRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.CloseViewAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.CloseViewRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.DescribeAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.DescribeRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.InfoAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.InfoRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.ListAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.ListRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.Operation;
import org.fuin.porelo.contracts.daemon.taskcontrol.ProjectsAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.ProjectsRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.RemoveAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.RemoveRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.ResultAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.ResultRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.ScreenAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.ScreenRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.ShowAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.ShowRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartReviewAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartReviewRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.StopAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.StopRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.StopStartAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.StopStartRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.TailAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.TailRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.TaskControlRoutes;
import org.fuin.porelo.contracts.daemon.taskcontrol.TaskControlServer;
import org.fuin.porelo.contracts.daemon.taskcontrol.WatchAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.WatchRequest;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;

/**
 * Serves the TaskControl contract, each call by the class of its function: {@link
 * TaskLifecycleMethods}, {@link TaskLogMethods}, {@link TaskStartMethods} and {@link
 * CheckoutReviewMethods}.
 */
final class TaskControlMethods implements TaskControlServer {

    /**
     * What the calls work with.
     *
     * @param context The machine.
     * @param inventory The daemon's one task inventory.
     * @param control The daemon's one task control.
     * @param reviews The daemon's one set of the review's parts.
     * @param listings What answers the calls of other areas.
     * @param kept This server's readings of the probes.
     * @param contracts The socket's contracts.
     * @param checkoutReviews Answers what a window asks of a checkout's reviews.
     */
    record Parts(
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            ReviewParts reviews,
            TaskListings listings,
            Offers.Kept kept,
            DaemonContracts contracts,
            CheckoutReviewMethods checkoutReviews) {}

    private final Parts parts;

    private final TaskStartMethods.Starting starting;

    /** Refuses an input of a function the daemon does not offer. */
    private final StartInputs inputs;

    /**
     * Constructor.
     *
     * @param parts What the calls work with.
     * @param starting Answers a start.
     */
    TaskControlMethods(final Parts parts, final TaskStartMethods.Starting starting) {
        this.parts = parts;
        this.starting = starting;
        this.inputs = new StartInputs(StartInputs.Parts.of(parts.contracts().functions()));
    }

    /**
     * Adds this contract to a socket's.
     *
     * @param contracts The socket's contracts.
     * @param server What serves it.
     */
    static void add(final DaemonContracts contracts, final TaskControlMethods server) {
        contracts.<Operation>add(
                guard ->
                        TaskControlRoutes.of(server, TaskControlMethods::allowed, guard)
                                // A window asks again at every change: the questions of a check
                                // nobody waits for any more stop, and nothing of it is kept.
                                .endingWithItsCaller(Operation.CAN_START));
    }

    /** Whom each call answers. */
    private static Allowed allowed(final Operation operation) {
        return switch (operation) {
            case INFO, LIST, PROJECTS, SHOW, START, STOP, TAIL, WATCH -> Allowed.OWNER_OR_TASK;
            // The two of a checkout's reviews use the person's forge identity.
            case AGENTS,
                    CAN_START,
                    CHECKOUT_PULL_REQUESTS,
                    CLOSE_VIEW,
                    DESCRIBE,
                    REMOVE,
                    RESULT,
                    SCREEN,
                    START_REVIEW,
                    STOP_START ->
                    Allowed.OWNER;
        };
    }

    @Override
    public AgentsAnswer agents(final Call<AgentsRequest> call) throws IOException {
        return parts.listings().agents(call);
    }

    @Override
    public ProjectsAnswer projects(final Call<ProjectsRequest> call) throws IOException {
        return parts.listings().projects(call);
    }

    @Override
    public InfoAnswer info(final Call<InfoRequest> call) {
        return DaemonInfo.answer(parts.contracts());
    }

    @Override
    public DescribeAnswer describe(final Call<DescribeRequest> call) {
        final DescribeAnswer answer =
                Offers.answer(parts.contracts().routes(), parts.context(), parts.kept());
        // A contract's routes list the calls of a function that is not offered too.
        return answer.toBuilder()
                .functions(
                        answer.functions().stream()
                                .filter(parts.contracts().functions()::offers)
                                .toList())
                .build();
    }

    @Override
    public ListAnswer list(final Call<ListRequest> call) {
        // The same question 'porelo task list' asks, answered by the same code. A second
        // implementation is how the two come to disagree about what is running.
        return TaskLifecycleMethods.list(parts.context(), parts.inventory());
    }

    @Override
    public void watch(final Call<WatchRequest> call, final Answers<? super WatchAnswer> answers)
            throws IOException {
        TaskLifecycleMethods.watch(parts.context(), parts.inventory(), answers);
    }

    @Override
    public ShowAnswer show(final Call<ShowRequest> call) {
        return TaskLifecycleMethods.show(parts.context(), call);
    }

    @Override
    public ResultAnswer result(final Call<ResultRequest> call) throws IOException {
        final ResultRequest request = call.request();
        return TaskLifecycleMethods.result(
                parts.context(), request.task(), TaskRequestMapper.on(request.now()));
    }

    @Override
    public StopAnswer stop(final Call<StopRequest> call) {
        return TaskLifecycleMethods.stop(parts.control(), parts.reviews(), call.request().task());
    }

    @Override
    public StopStartAnswer stopStart(final Call<StopStartRequest> call) throws IOException {
        return TaskLifecycleMethods.stopStart(parts.context(), call.request().id());
    }

    @Override
    public CloseViewAnswer closeView(final Call<CloseViewRequest> call) {
        return TaskLifecycleMethods.closeView(parts.context(), call.request().task());
    }

    @Override
    public RemoveAnswer remove(final Call<RemoveRequest> call) {
        return TaskLifecycleMethods.remove(parts.control(), parts.reviews(), call.request());
    }

    @Override
    public void tail(final Call<TailRequest> call, final Answers<? super TailAnswer> answers)
            throws IOException {
        TaskLogMethods.tail(parts.context(), call.request(), answers);
    }

    @Override
    public ScreenAnswer screen(final Call<ScreenRequest> call) {
        return TaskLogMethods.screen(parts.context(), call.request());
    }

    @Override
    public CanStartAnswer canStart(final Call<CanStartRequest> call) throws IOException {
        return TaskStartMethods.canStart(parts.context(), inputs, call);
    }

    @Override
    public void start(final Call<StartRequest> call, final Answers<? super StartAnswer> answers)
            throws IOException {
        TaskStartMethods.start(starting, inputs, call, answers);
    }

    @Override
    public CheckoutPullRequestsAnswer checkoutPullRequests(
            final Call<CheckoutPullRequestsRequest> call) {
        return parts.checkoutReviews().find(call.request());
    }

    @Override
    public void startReview(
            final Call<StartReviewRequest> call, final Answers<? super StartReviewAnswer> answers)
            throws IOException {
        parts.checkoutReviews().start(call, answers);
    }
}
