package org.fuin.porelo.daemon;

import java.io.IOException;
import java.net.URI;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.BranchReviews;
import org.fuin.porelo.app.gate.RunPlaceCheck;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.OnlineStart;
import org.fuin.porelo.app.model.WorkOrigin;
import org.fuin.porelo.app.task.CheckedTask;
import org.fuin.porelo.app.task.ReviewerTaskStart;
import org.fuin.porelo.app.task.RunEndedReading;
import org.fuin.porelo.app.task.StartNeeds;
import org.fuin.porelo.app.task.StartRefusal;
import org.fuin.porelo.app.task.StartResult;
import org.fuin.porelo.app.task.StartTold;
import org.fuin.porelo.contracts.daemon.taskcontrol.AgentNotNamed;
import org.fuin.porelo.contracts.daemon.taskcontrol.CheckoutPullRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.CheckoutPullRequestsAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.CheckoutPullRequestsRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartReviewAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartReviewRequest;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.gate.review.Right;
import org.jspecify.annotations.Nullable;

/**
 * Answers what a window asks of a checkout's reviews: which pull requests are open from a branch,
 * and the start of a review of one, guarded or online, as {@code porelo review} makes it.
 */
final class CheckoutReviewMethods {

    /**
     * What the calls work with.
     *
     * @param reviews Settles which pull request and which task; one for the server's whole life.
     * @param agents The names of the agents installed.
     * @param certifying Refuses with {@link StartNeeds.Missing} while no key of the person
     *     certifies an online review's task.
     * @param pushing Refuses with {@link StartNeeds.Missing} or {@link ProjectException} while an
     *     online review of a checkout, named by its top folder, could not push to its forge.
     * @param joining Adds a checkout to {@code default}, as a start in it does.
     * @param starting Answers a start.
     */
    record Parts(
            BranchReviews reviews,
            Supplier<List<String>> agents,
            Runnable certifying,
            Consumer<Path> pushing,
            Joining joining,
            TaskStartMethods.Starting starting) {

        /**
         * Returns this machine's.
         *
         * @param context The machine.
         * @param starting Answers a start.
         * @return The parts.
         */
        static Parts of(final PoreloContext context, final TaskStartMethods.Starting starting) {
            return new Parts(
                    BranchReviews.of(
                            context, task -> RunEndedReading.works(context, task.container())),
                    () -> {
                        try (InstalledAgents installed = context.agents()) {
                            return List.copyOf(installed.names());
                        }
                    },
                    () -> StartNeeds.of(context).refuseUncertified(),
                    top ->
                            StartNeeds.of(context)
                                    .refuseOnline(OnlineStart.ofCheckout(context, top).address()),
                    (top, pullRequest, rights) -> {
                        // Before the checkout is added: a start that lacks a credential adds none.
                        StartNeeds.of(context)
                                .refusePullRequest(
                                        pullRequest,
                                        GateSupport.byName(context, DefaultProject.NAME).reviews(),
                                        rights);
                        return WorkOrigin.fromCheckout(context, top);
                    },
                    starting);
        }
    }

    /** Adds a checkout to {@code default}, as a start in it does. */
    @FunctionalInterface
    interface Joining {

        /**
         * Adds it, or finds it there.
         *
         * @param top The checkout's top folder.
         * @param pullRequest The pull request to be reviewed.
         * @param rights What the review may do there.
         * @return The project and the repository's name there.
         * @throws ProjectException When it cannot be a task's; nothing was added.
         */
        WorkOrigin.Choice join(Path top, URI pullRequest, Set<Right> rights);
    }

    private final Parts parts;

    /**
     * Constructor.
     *
     * @param parts What the calls work with.
     */
    CheckoutReviewMethods(final Parts parts) {
        this.parts = parts;
    }

    /**
     * Answers {@code CheckoutPullRequests}.
     *
     * @param request What the call asks.
     * @return One page.
     */
    CheckoutPullRequestsAnswer find(final CheckoutPullRequestsRequest request) {
        final Path checkout = checkout(request.checkout());
        if (request.branch().isEmpty()) {
            throw new InvalidParameter("branch");
        }
        final BranchReviews.Page page;
        try {
            page = parts.reviews().find(checkout, request.branch(), request.cursor());
        } catch (final RunPlaceCheck.Refused ex) {
            throw RunPlaces.refusal(ex.refusal());
        }
        return new CheckoutPullRequestsAnswer(
                page.rows().stream().map(CheckoutReviewMethods::row).toList(), page.cursor());
    }

    private static CheckoutPullRequest row(final BranchReviews.Row row) {
        return new CheckoutPullRequest(
                row.number(), row.url(), row.title(), row.target(), row.task(), row.working());
    }

    /**
     * Answers {@code StartReview}; it returns when the agent's run ended.
     *
     * <p>Without {@code online} the review is guarded. A task that reviewed the pull request before
     * runs again only in the class it has; for the other one, and where its class cannot be read,
     * the call is {@code ReviewKeepsClass}. An online review without a key that certifies its task
     * ends with {@code certification_refused}. Nothing is made in either case.
     *
     * @param call The call.
     * @param answers Where the answers go.
     * @throws IOException If an answer cannot be sent.
     */
    void start(
            final Call<StartReviewRequest> call, final Answers<? super StartReviewAnswer> answers)
            throws IOException {
        final StartReviewRequest request = call.request();
        final Path checkout = checkout(request.checkout());
        final BranchReviews.Starting review;
        final BranchReviews.At at;
        try {
            at = parts.reviews().at(checkout, request.url());
            requireAgent(request.agent());
            review =
                    parts.reviews()
                            .start(
                                    at,
                                    TaskRequestMapper.on(request.online())
                                            ? SecurityClass.ONLINE
                                            : SecurityClass.GUARDED);
        } catch (final RunPlaceCheck.Refused ex) {
            throw RunPlaces.refusal(ex.refusal());
        }
        try (review) {
            start(call, at, review, new Told(review.task(), answers));
        }
    }

    private void start(
            final Call<StartReviewRequest> call,
            final BranchReviews.At at,
            final BranchReviews.Starting review,
            final Told told)
            throws IOException {
        final boolean online = review.securityClass() == SecurityClass.ONLINE;
        if (online) {
            // Also for one run again: its start names no class, so it asks for no key.
            try {
                parts.certifying().run();
            } catch (final StartNeeds.Missing ex) {
                told.nothingMade(ex.reason(), String.valueOf(ex.getMessage()));
                return;
            }
        }
        final BranchReviews.Reviewer again = review.again();
        final String project;
        final String repository;
        if (again != null) {
            project = again.task().project();
            repository = again.task().repository();
        } else {
            final WorkOrigin.Choice joined;
            try {
                if (online) {
                    // Before the checkout is added, as the start that asks again comes after it.
                    parts.pushing().accept(at.top());
                }
                joined =
                        parts.joining()
                                .join(at.top(), at.pullRequest(), Set.copyOf(review.rights()));
            } catch (final StartNeeds.Missing ex) {
                told.nothingMade(ex.reason(), String.valueOf(ex.getMessage()));
                return;
            } catch (final ProjectException ex) {
                told.nothingMade(StartRefusal.PROJECT_REFUSED, String.valueOf(ex.getMessage()));
                return;
            }
            project = joined.project();
            repository = joined.repository();
        }
        final StartReviewRequest request = call.request();
        try {
            parts.starting()
                    .answer(
                            ReviewerTaskStart.request(
                                    project,
                                    repository,
                                    review.task(),
                                    review.pullRequest(),
                                    again == null ? review.rights() : null,
                                    again == null && online,
                                    TaskRequestMapper.orNull(request.agent()),
                                    request.text(),
                                    request.certify()),
                            again == null
                                    ? StartTold.NOTHING
                                    : StartTold.bringingBack(
                                            new CheckedTask(
                                                    again.id(),
                                                    review.securityClass(),
                                                    again.parts())),
                            told,
                            call.caller());
        } catch (final org.fuin.porelo.app.model.NoAgent refused) {
            told.nothingMade(
                    StartRefusal.AGENT_MISSING, refused.task() + " was started without an agent");
        } catch (final ContractException refused) {
            final StartResult.Refused said = ReviewStartRefusals.of(refused);
            if (said == null) {
                throw refused;
            }
            told.nothingMade(said);
        }
    }

    /** Refuses a call that leaves the choice open; without any agent the start itself refuses. */
    private void requireAgent(final @Nullable String named) {
        if (TaskRequestMapper.orNull(named) != null) {
            return;
        }
        final List<String> installed = parts.agents().get();
        if (installed.size() > 1) {
            throw new AgentNotNamed(
                    installed,
                    "several agents are installed here: "
                            + String.join(", ", installed)
                            + "; choose the one that reviews");
        }
    }

    private static Path checkout(final String named) {
        final Path checkout;
        try {
            checkout = Path.of(named);
        } catch (final InvalidPathException ex) {
            throw new InvalidParameter("checkout");
        }
        if (!checkout.isAbsolute()) {
            throw new InvalidParameter("checkout");
        }
        return checkout;
    }

    /** The start's answers, each with the review's task. */
    private record Told(String task, Answers<? super StartReviewAnswer> answers)
            implements Answers<StartAnswer> {

        @Override
        public boolean streaming() {
            return answers.streaming();
        }

        @Override
        public void more(final StartAnswer answer) throws IOException {
            answers.more(new StartReviewAnswer(task, answer));
        }

        @Override
        public void last(final StartAnswer answer) throws IOException {
            answers.last(new StartReviewAnswer(task, answer));
        }

        @Override
        public boolean open() {
            return answers.open();
        }

        /** Answers as a start refused before anything was made does. */
        void nothingMade(final StartRefusal reason, final String said) throws IOException {
            nothingMade(new StartResult.Refused(reason, List.of(said), true));
        }

        void nothingMade(final StartResult.Refused refused) throws IOException {
            final StartOutput output = StartOutput.collected();
            output.ended(refused);
            last(
                    StartAnswer.builder()
                            .container("")
                            .exitCode((long) refused.exitCode())
                            .reason(TaskStart.word(refused.reason()))
                            .action("CREATE")
                            .output(output.output())
                            .build());
        }
    }
}
