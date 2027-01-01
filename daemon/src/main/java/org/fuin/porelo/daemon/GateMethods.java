package org.fuin.porelo.daemon;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.fuin.porelo.app.DeliveredOrigins;
import org.fuin.porelo.app.account.ForgeFactsView;
import org.fuin.porelo.app.base.AccountOwner;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.ApprovalBranch;
import org.fuin.porelo.app.gate.ArrivalVerdicts;
import org.fuin.porelo.app.gate.CommentIntake;
import org.fuin.porelo.app.gate.GateAddress;
import org.fuin.porelo.app.gate.GateApproving;
import org.fuin.porelo.app.gate.GateCaller;
import org.fuin.porelo.app.gate.GateEnds;
import org.fuin.porelo.app.gate.GateRejecting;
import org.fuin.porelo.app.gate.HeldItemRows;
import org.fuin.porelo.app.gate.HostArrivalLedger;
import org.fuin.porelo.app.gate.PendingBundling;
import org.fuin.porelo.app.gate.PushRejection;
import org.fuin.porelo.app.gate.ReviewOpen;
import org.fuin.porelo.app.gate.SourcesNotReleased;
import org.fuin.porelo.app.gate.WaitingFetch;
import org.fuin.porelo.app.kernel.AnswerSize;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.app.model.HostPullRequestReader;
import org.fuin.porelo.app.model.PushCredentialHelp;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.project.HostGatherPush;
import org.fuin.porelo.app.task.ProjectTaking;
import org.fuin.porelo.app.taskstate.ReviewText;
import org.fuin.porelo.app.taskstate.TaskProtection;
import org.fuin.porelo.app.vault.HostGatherRefusal;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.PlaceUnreadable;
import org.fuin.porelo.contracts.daemon.gate.AdaptersAnswer;
import org.fuin.porelo.contracts.daemon.gate.AdaptersRequest;
import org.fuin.porelo.contracts.daemon.gate.AlreadyUpstream;
import org.fuin.porelo.contracts.daemon.gate.ApproveAnswer;
import org.fuin.porelo.contracts.daemon.gate.ApproveRequest;
import org.fuin.porelo.contracts.daemon.gate.Arrival;
import org.fuin.porelo.contracts.daemon.gate.ArrivalSigner;
import org.fuin.porelo.contracts.daemon.gate.ArrivalsAnswer;
import org.fuin.porelo.contracts.daemon.gate.ArrivalsRequest;
import org.fuin.porelo.contracts.daemon.gate.BeginRunAnswer;
import org.fuin.porelo.contracts.daemon.gate.BeginRunRequest;
import org.fuin.porelo.contracts.daemon.gate.BranchRefused;
import org.fuin.porelo.contracts.daemon.gate.BranchRequired;
import org.fuin.porelo.contracts.daemon.gate.BundleTooLarge;
import org.fuin.porelo.contracts.daemon.gate.CommentAnswer;
import org.fuin.porelo.contracts.daemon.gate.CommentRequest;
import org.fuin.porelo.contracts.daemon.gate.CommentsAnswer;
import org.fuin.porelo.contracts.daemon.gate.CommentsRequest;
import org.fuin.porelo.contracts.daemon.gate.CommitNotNamed;
import org.fuin.porelo.contracts.daemon.gate.CredentialTryPushAnswer;
import org.fuin.porelo.contracts.daemon.gate.CredentialTryPushRequest;
import org.fuin.porelo.contracts.daemon.gate.DecideItemAnswer;
import org.fuin.porelo.contracts.daemon.gate.DecideItemRequest;
import org.fuin.porelo.contracts.daemon.gate.DeliveredOrigin;
import org.fuin.porelo.contracts.daemon.gate.EditItemAnswer;
import org.fuin.porelo.contracts.daemon.gate.EditItemRequest;
import org.fuin.porelo.contracts.daemon.gate.GateRoutes;
import org.fuin.porelo.contracts.daemon.gate.GateServer;
import org.fuin.porelo.contracts.daemon.gate.HeldItemFileAnswer;
import org.fuin.porelo.contracts.daemon.gate.HeldItemFileRequest;
import org.fuin.porelo.contracts.daemon.gate.HeldItemsAnswer;
import org.fuin.porelo.contracts.daemon.gate.HeldItemsRequest;
import org.fuin.porelo.contracts.daemon.gate.LandedAnswer;
import org.fuin.porelo.contracts.daemon.gate.LandedRequest;
import org.fuin.porelo.contracts.daemon.gate.MovedSinceReview;
import org.fuin.porelo.contracts.daemon.gate.OpenPoint;
import org.fuin.porelo.contracts.daemon.gate.Operation;
import org.fuin.porelo.contracts.daemon.gate.PendingAnswer;
import org.fuin.porelo.contracts.daemon.gate.PendingBundleAnswer;
import org.fuin.porelo.contracts.daemon.gate.PendingBundleRequest;
import org.fuin.porelo.contracts.daemon.gate.PendingPush;
import org.fuin.porelo.contracts.daemon.gate.PendingRequest;
import org.fuin.porelo.contracts.daemon.gate.PullRequestsAnswer;
import org.fuin.porelo.contracts.daemon.gate.PullRequestsPageAnswer;
import org.fuin.porelo.contracts.daemon.gate.PullRequestsPageRequest;
import org.fuin.porelo.contracts.daemon.gate.PullRequestsRequest;
import org.fuin.porelo.contracts.daemon.gate.PushToCentralAnswer;
import org.fuin.porelo.contracts.daemon.gate.PushToCentralRequest;
import org.fuin.porelo.contracts.daemon.gate.PushTooLarge;
import org.fuin.porelo.contracts.daemon.gate.RejectAnswer;
import org.fuin.porelo.contracts.daemon.gate.RejectRequest;
import org.fuin.porelo.contracts.daemon.gate.ReplyAnswer;
import org.fuin.porelo.contracts.daemon.gate.ReplyRequest;
import org.fuin.porelo.contracts.daemon.gate.ResolveThreadAnswer;
import org.fuin.porelo.contracts.daemon.gate.ResolveThreadRequest;
import org.fuin.porelo.contracts.daemon.gate.ReviewAnswer;
import org.fuin.porelo.contracts.daemon.gate.ReviewCommit;
import org.fuin.porelo.contracts.daemon.gate.ReviewFile;
import org.fuin.porelo.contracts.daemon.gate.ReviewOpenAnswer;
import org.fuin.porelo.contracts.daemon.gate.ReviewOpenRequest;
import org.fuin.porelo.contracts.daemon.gate.ReviewPageAnswer;
import org.fuin.porelo.contracts.daemon.gate.ReviewPageRequest;
import org.fuin.porelo.contracts.daemon.gate.ReviewRequest;
import org.fuin.porelo.contracts.daemon.gate.ReviewRun;
import org.fuin.porelo.contracts.daemon.gate.ReviewSummaryAnswer;
import org.fuin.porelo.contracts.daemon.gate.ReviewSummaryRequest;
import org.fuin.porelo.contracts.daemon.gate.SignedMergeMakeAnswer;
import org.fuin.porelo.contracts.daemon.gate.SignedMergeMakeRequest;
import org.fuin.porelo.contracts.daemon.gate.SignedMergePrepareAnswer;
import org.fuin.porelo.contracts.daemon.gate.SignedMergePrepareRequest;
import org.fuin.porelo.contracts.daemon.gate.VerifyCommitSignatureAnswer;
import org.fuin.porelo.contracts.daemon.gate.VerifyCommitSignatureRequest;
import org.fuin.porelo.contracts.daemon.gate.WatchPullRequestsAnswer;
import org.fuin.porelo.contracts.daemon.gate.WatchPullRequestsRequest;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.ReviewRanking;
import org.fuin.porelo.gate.review.Body;
import org.fuin.porelo.gate.review.Decision;
import org.fuin.porelo.gate.review.Held;
import org.fuin.porelo.gate.review.HoldJournal;
import org.fuin.porelo.gate.review.HoldRefused;
import org.fuin.porelo.gate.review.Kept;
import org.fuin.porelo.gate.review.LineAnchor;
import org.fuin.porelo.gate.review.Origin;
import org.fuin.porelo.gate.review.OwnerAccount;
import org.fuin.porelo.gate.review.Push;
import org.fuin.porelo.gate.review.ReviewComment;
import org.fuin.porelo.gate.review.ReviewCounts;
import org.fuin.porelo.gate.review.ReviewError;
import org.fuin.porelo.gate.review.ReviewHolds;
import org.fuin.porelo.gate.review.ReviewItem;
import org.fuin.porelo.gate.review.ReviewRefusal;
import org.fuin.porelo.gate.review.ReviewRefused;
import org.fuin.porelo.gate.review.ReviewReply;
import org.fuin.porelo.gate.review.ReviewStore;
import org.fuin.porelo.gate.review.ReviewThread;
import org.fuin.porelo.gate.review.ReviewWriter;
import org.fuin.porelo.gate.review.Side;
import org.fuin.porelo.gate.review.Suggestion;
import org.fuin.porelo.gate.review.ThreadState;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * The daemon's methods for the gate: what is waiting, its review and the decision.
 *
 * <p>The one crossing where work leaves the machine. These are thin over GitGate, which is what the
 * CLI drives too, so an approval means the same thing from either.
 */
final class GateMethods implements GateServer {

    /** How long WatchPullRequests waits before it reads the forge again. */
    static final Duration PULL_REQUEST_POLL = Duration.ofSeconds(5);

    private final Parts parts;

    private GateMethods(final Parts parts) {
        this.parts = parts;
    }

    /**
     * What the gate's methods work on.
     *
     * @param context The machine.
     * @param comments The waiting pushes, the check, the store, the writer and the counts.
     * @param open Reads what is open at a place, as {@code porelo review open} does.
     * @param holds The held items, the same the command line decides on.
     * @param released Sends what the owner released, run after a release is answered.
     * @param begin Begins a task's run at the place its start recorded.
     * @param pullRequests Readings too large for one answer, kept for their pages.
     * @param reviews Reviews just read, kept for their pages.
     * @param merges Shows, signs and pushes a change that waits on another machine.
     * @param mirrors Finds the mirror the commits of a held item's run are in.
     */
    record Parts(
            PoreloContext context,
            CommentIntake.Parts comments,
            ReviewOpen open,
            ReviewHolds holds,
            Runnable released,
            Function<String, BeginRunAnswer> begin,
            PullRequestPages pullRequests,
            KeptReviews reviews,
            SignedMergeMethods merges,
            Mirrors mirrors) {}

    /** Finds the mirror the commits of a held item's run are in. */
    @FunctionalInterface
    interface Mirrors {

        /**
         * Finds it.
         *
         * @param held The item.
         * @return The mirror of the repository its run worked at.
         * @throws org.fuin.porelo.gate.review.PlaceUnreadable When no task or no mirror is there.
         */
        Path of(Held held) throws org.fuin.porelo.gate.review.PlaceUnreadable;
    }

    /**
     * Adds the contract over this machine's gate, and to the sweep what it releases and sends.
     *
     * @param contracts What the socket serves.
     * @param context The machine.
     * @param sweep The server's timer.
     * @param comments The review's parts, the same the command line and a pass by hand use.
     * @param reviews The daemon's one set of the review's parts.
     */
    static void add(
            final DaemonContracts contracts,
            final PoreloContext context,
            final ReadingSweep sweep,
            final CommentIntake.Parts comments,
            final ReviewParts reviews) {
        final Parts parts =
                new Parts(
                        context,
                        comments,
                        ReviewOpen.of(context),
                        new HoldJournal(context.paths().gate().reviewHolds()),
                        reviews::send,
                        reviews::begun,
                        new PullRequestPages(Instant::now),
                        new KeptReviews(Instant::now),
                        SignedMergeMethods.of(context, sweep),
                        held -> ReviewParts.mirror(context, held));
        sendOnTimer(sweep, reviews::send);
        sweep.add(parts.pullRequests()::release);
        sweep.add(parts.reviews()::release);
        add(contracts, parts);
    }

    /**
     * Adds the contract.
     *
     * @param contracts What the socket serves.
     * @param parts What it works on.
     */
    static void add(final DaemonContracts contracts, final Parts parts) {
        final GateMethods methods = new GateMethods(parts);
        contracts.<Operation>add(
                guard ->
                        GateRoutes.of(
                                        methods,
                                        operation ->
                                                switch (operation) {
                                                    case ARRIVALS, PENDING, REVIEW, REVIEW_PAGE ->
                                                            Allowed.OWNER_OR_TASK;
                                                    case ADAPTERS,
                                                            APPROVE,
                                                            BEGIN_RUN,
                                                            COMMENT,
                                                            COMMENTS,
                                                            CREDENTIAL_TRY_PUSH,
                                                            DECIDE_ITEM,
                                                            EDIT_ITEM,
                                                            HELD_ITEMS,
                                                            HELD_ITEM_FILE,
                                                            LANDED,
                                                            PENDING_BUNDLE,
                                                            PULL_REQUESTS,
                                                            PULL_REQUESTS_PAGE,
                                                            PUSH_TO_CENTRAL,
                                                            REJECT,
                                                            REPLY,
                                                            RESOLVE_THREAD,
                                                            REVIEW_OPEN,
                                                            REVIEW_SUMMARY,
                                                            SIGNED_MERGE_MAKE,
                                                            SIGNED_MERGE_PREPARE,
                                                            VERIFY_COMMIT_SIGNATURE,
                                                            WATCH_PULL_REQUESTS ->
                                                            Allowed.OWNER;
                                                },
                                        guard)
                                // Git's reads for a review nobody waits for any more stop, and a
                                // reading cut short is never kept.
                                .endingWithItsCaller(Operation.REVIEW, Operation.REVIEW_PAGE));
    }

    /**
     * Has the sweep's timer start a pass of the released items' send as well. A release decided on
     * the command line writes the hold itself and calls no method here, and a retry's time passes
     * with no call at all: without the timer neither would ever be sent.
     *
     * @param sweep The server's timer.
     * @param send Starts one send pass.
     */
    static void sendOnTimer(final ReadingSweep sweep, final Runnable send) {
        sweep.add(send);
    }

    /**
     * Returns how long WatchPullRequests waits before it reads the forge again.
     *
     * @param limits The factors.
     * @return {@link #PULL_REQUEST_POLL} under {@code polling}.
     */
    static Duration pullRequestPoll(final LimitFactors limits) {
        return limits.polling(PULL_REQUEST_POLL);
    }

    @Override
    public AdaptersAnswer adapters(final Call<AdaptersRequest> call) {
        return AdapterMethods.adapters(parts.context());
    }

    @Override
    public VerifyCommitSignatureAnswer verifyCommitSignature(
            final Call<VerifyCommitSignatureRequest> call) {
        return CommitSignatureMethods.verify(call.request());
    }

    /** A start that is not the daemon's own begins its run here, where every task's run is kept. */
    @Override
    public BeginRunAnswer beginRun(final Call<BeginRunRequest> call) {
        return parts.begin().apply(call.request().task());
    }

    @Override
    public ApproveAnswer approve(final Call<ApproveRequest> call) {
        return withinLimit(() -> call.request().name(), () -> approved(call));
    }

    private ApproveAnswer approved(final Call<ApproveRequest> call) {
        return approve(call.request(), parts.context(), AccountOwner.current());
    }

    /**
     * For work merged elsewhere: the interface takes it as a bundle, a person merges and signs it
     * on their own computer and pushes it, and Landed clears it once the upstream holds it. Nothing
     * is signed or pushed here.
     */
    @Override
    public PendingBundleAnswer pendingBundle(final Call<PendingBundleRequest> call) {
        return withinLimit(() -> call.request().name(), () -> bundled(call));
    }

    private PendingBundleAnswer bundled(final Call<PendingBundleRequest> call) {
        final PendingBundleRequest request = call.request();
        final GitGate gate =
                GateOpening.gate(
                        new GateAddress(
                                request.project(), request.upstream(), request.repository()),
                        parts.context());
        return pendingBundle(new PendingBundling(gate)::bundle, request.name());
    }

    @Override
    public SignedMergePrepareAnswer signedMergePrepare(final Call<SignedMergePrepareRequest> call) {
        return parts.merges().prepare(call.request());
    }

    @Override
    public SignedMergeMakeAnswer signedMergeMake(final Call<SignedMergeMakeRequest> call) {
        return parts.merges().make(call.request());
    }

    @Override
    public LandedAnswer landed(final Call<LandedRequest> call) {
        return landed(call.request(), parts.context());
    }

    @Override
    public RejectAnswer reject(final Call<RejectRequest> call) {
        // The same store and writer the review's own calls use.
        return reject(
                call.request(),
                parts.context(),
                parts.comments().store(),
                parts.comments().writer(),
                AccountOwner.current());
    }

    @Override
    public void pushToCentral(
            final Call<PushToCentralRequest> call,
            final Answers<? super PushToCentralAnswer> answers)
            throws IOException {
        final PushToCentralRequest request = call.request();
        final List<String> selected = request.repositories();
        pushToCentral(
                (progress, open) ->
                        new HostGatherPush(parts.context())
                                .push(
                                        request.project(),
                                        // None selects every repository of the person's settings.
                                        selected == null ? List.of() : selected,
                                        progress,
                                        open),
                answers);
    }

    @Override
    public PullRequestsAnswer pullRequests(final Call<PullRequestsRequest> call) {
        final String project = call.request().project();
        final HostPullRequestReader reader = new HostPullRequestReader(parts.context());
        return pullRequestReply(
                taking(reader, project),
                () -> reader.poll(project, List.of()),
                parts.pullRequests(),
                project);
    }

    @Override
    public PullRequestsPageAnswer pullRequestsPage(final Call<PullRequestsPageRequest> call) {
        final PullRequestsPageRequest request = call.request();
        return parts.pullRequests().page(request.project(), request.reading(), request.from());
    }

    @Override
    public void watchPullRequests(
            final Call<WatchPullRequestsRequest> call,
            final Answers<? super WatchPullRequestsAnswer> answers)
            throws IOException {
        final String project = call.request().project();
        final HostPullRequestReader reader = new HostPullRequestReader(parts.context());
        final Duration poll = pullRequestPoll(parts.context().limits());
        watchPullRequests(
                taking(reader, project),
                previous -> reader.poll(project, previous),
                parts.pullRequests(),
                project,
                answers,
                () -> pause(poll));
    }

    private ProjectQuestion taking(final HostPullRequestReader reader, final String project) {
        return takingWhereCarried(
                () -> reader.takesFirst(project),
                () -> ProjectTaking.takeToAsk(parts.context(), project));
    }

    private static void pause(final Duration poll) {
        try {
            Thread.sleep(poll);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", ex);
        }
    }

    @Override
    public ArrivalsAnswer arrivals(final Call<ArrivalsRequest> call) {
        final ArrivalsRequest request = call.request();
        final Map<String, Object> read =
                HostArrivalLedger.read(request.project(), request.repository());
        final List<Arrival> entries = new ArrayList<>();
        if (read.get("entries") instanceof List<?> rows) {
            for (final Object row : rows) {
                if (row instanceof Map<?, ?> arrival) {
                    entries.add(arrival(arrival));
                }
            }
        }
        return ArrivalsAnswer.builder()
                .state(String.valueOf(read.get("state")))
                .why(optional(read, "why"))
                .entries(entries)
                .build();
    }

    /** A judgement of the host's ledger, which its reading held to the contract's members. */
    private static Arrival arrival(final Map<?, ?> row) {
        return Arrival.builder()
                .verdict(String.valueOf(row.get("verdict")))
                .arrived(String.valueOf(row.get("arrived")))
                .commit(optional(row, "commit"))
                .ref(optional(row, "ref"))
                .signer(
                        row.get("signer") instanceof Map<?, ?> signer
                                ? ArrivalSigner.builder()
                                        .kind(String.valueOf(signer.get("kind")))
                                        .fingerprint(String.valueOf(signer.get("fingerprint")))
                                        .principal(optional(signer, "principal"))
                                        .certificate(optional(signer, "certificate"))
                                        .signed_by(optional(signer, "signed_by"))
                                        .build()
                                : null)
                .build();
    }

    private static @Nullable String optional(final Map<?, ?> row, final String member) {
        return row.get(member) instanceof String text ? text : null;
    }

    @FunctionalInterface
    interface GatheredPush {
        HostGatherPush.Result run(HostGatherPush.Progress progress, BooleanSupplier open)
                throws IOException;
    }

    /**
     * The command that shows on this machine the whole review a {@code Review} call asked for: the
     * same project, repository, upstream, base and line-ending switch, every name resolved.
     */
    static List<String> reviewCommand(
            final ReviewRequest request,
            final PoreloContext context,
            final String name,
            final @Nullable String against,
            final String commit) {
        final Project project = GateOpening.project(request.project(), context);
        final List<String> command =
                new java.util.ArrayList<>(
                        List.of(
                                "porelo",
                                "gate",
                                "review",
                                "--project",
                                project.name(),
                                "--repository",
                                GateSupport.repository(
                                                project, repositoryName(request.repository()))
                                        .name()));
        final String upstream = request.upstream();
        if (upstream != null && !upstream.isEmpty()) {
            command.addAll(List.of("--upstream", upstream));
        }
        // An explicit empty base keeps the CLI from selecting a newer default.
        command.addAll(List.of("--against", against == null ? "" : against));
        if (Boolean.TRUE.equals(request.ignoreLineEndings())) {
            command.add("--ignore-line-endings");
        }
        command.addAll(List.of("--commit", commit));
        command.addAll(List.of("--", name));
        return List.copyOf(command);
    }

    /**
     * What a review is read from: the gate, the push's name, its waiting commit and the base, each
     * resolved once; ReviewPage takes the base Review resolved, so both read the same review.
     *
     * @param gate The repository's gate.
     * @param name The pending push's name.
     * @param head The commit waiting under it.
     * @param against The base, or {@code null} for the whole history.
     * @param baseBranch The branch the base was taken from, or {@code null} where the caller named
     *     the base, there is none or it lies on no branch.
     * @param ignoreLineEndings Whether whitespace at line endings is ignored in the diff.
     * @param ciPaths Where CI definitions sit: what the installed forge adapters declare and what
     *     the project file lists.
     * @param unacceptedBase The line that says the base holds work nobody accepted, or {@code
     *     null}.
     */
    record Reading(
            GitGate gate,
            String name,
            GitGate.Waiting head,
            @Nullable String against,
            @Nullable String baseBranch,
            boolean ignoreLineEndings,
            List<String> ciPaths,
            @Nullable String unacceptedBase) {

        /**
         * Returns the ranked files and the patch.
         *
         * @return The review.
         */
        ReviewRanking.Review ranked() {
            return gate.rankedReview(head, against, ignoreLineEndings, ciPaths);
        }

        /**
         * Returns what names this review among the reviews kept for their pages.
         *
         * @return The key.
         */
        KeptReviews.Key key() {
            return new KeptReviews.Key(
                    gate.mirror().toString(),
                    name,
                    head.commit(),
                    against == null ? "" : against,
                    ignoreLineEndings);
        }
    }

    /** Resolves what a Review call reads, its base the default one unless the call names one. */
    private static Reading reading(final ReviewRequest request, final PoreloContext context) {
        final GitGate gate =
                GateOpening.gate(
                        new GateAddress(
                                request.project(), request.upstream(), request.repository()),
                        context);
        final String name = request.name();
        // A mistyped name is answered with what does wait.
        final GitGate.Waiting head = gate.pendingWork(name);
        // A base the client named that names nothing is refused, never taken as none.
        final String asked = request.against();
        final String named = asked == null || asked.isBlank() ? null : asked;
        final TaskBase.Against recorded =
                named == null
                        ? TaskBase.against(
                                context,
                                GateOpening.project(request.project(), context),
                                name,
                                gate)
                        : null;
        final String against =
                named != null
                        ? gate.namedBase(named)
                        : gate.reviewBase(java.util.Objects.requireNonNull(recorded).ref());
        return new Reading(
                gate,
                name,
                head,
                against,
                recorded == null || against == null ? null : recorded.branch(),
                Boolean.TRUE.equals(request.ignoreLineEndings()),
                ciPaths(request.project(), context),
                recorded == null ? null : TaskBase.unacceptedBase(gate, recorded.ref(), against));
    }

    /** Where CI definitions sit for the project of a call: its adapters' and its own. */
    private static List<String> ciPaths(final String project, final PoreloContext context) {
        return ForgeFactsView.reused(context)
                .ciPaths(GateOpening.project(project, context).reviews());
    }

    /**
     * Answers a call that reads waiting work, naming work past the limit as such.
     *
     * @param name The work's name, read only then: the answer checks the call's fields in its
     *     order.
     */
    static <T> T withinLimit(final Supplier<String> name, final Supplier<T> answer) {
        try {
            return answer.get();
        } catch (final GateException.TooLargeToReview ex) {
            throw new PushTooLarge(name.get(), ex.commit(), ex.limit());
        }
    }

    /** Takes pending work through a bundling and says its refusals as the interface's errors. */
    @FunctionalInterface
    interface Bundling {
        PendingBundling.Result bundle(PendingBundling.Request request) throws IOException;
    }

    /** Bundles the pending work of a name and answers it. */
    static PendingBundleAnswer pendingBundle(final Bundling bundling, final String name) {
        try {
            final var result = bundling.bundle(new PendingBundling.Request(name));
            return PendingBundleAnswer.builder()
                    .bundle(Base64.getEncoder().encodeToString(result.bytes()))
                    .bytes(result.size())
                    .build();
        } catch (PendingBundling.TooLarge ex) {
            throw new BundleTooLarge(ex.bytes(), GitGate.BUNDLE_LIMIT);
        } catch (PendingBundling.NoScratch ex) {
            throw new Failed(
                    FileFailure.said(
                            "no scratch directory for the pending work's bundle", ex.failure()));
        } catch (IOException ex) {
            throw new Failed(
                    FileFailure.said("the pending work of " + name + " cannot be bundled", ex));
        }
    }

    /** The commits of a review, newest first, as Review.commits holds them. */
    private static List<ReviewCommit> commits(final Reading reading) {
        return reading.gate().made(reading.head(), reading.against()).stream()
                .map(GateMethods::commit)
                .toList();
    }

    /** One commit, as a review and a merge show it. */
    static ReviewCommit commit(final GitGate.Made made) {
        return ReviewCommit.builder()
                .commit(made.commit())
                .subject(made.subject())
                .author(made.author())
                .committer(made.committer())
                .trailers(made.trailers())
                .message(made.message() == null ? "" : made.message())
                .build();
    }

    /** The files of a review, ranked, as Review.files holds them. */
    private static List<ReviewFile> files(
            final String project,
            final PoreloContext context,
            final Reading reading,
            final ReviewRanking.Review review) {
        // Matched by content against what was handed into the task that pushed.
        final Map<String, DeliveredOrigins.Origin> origins =
                DeliveredOrigins.of(
                        HandIns.of(context)
                                .deliveredForPush(
                                        GateOpening.project(project, context).name(),
                                        reading.name()),
                        reading.gate()
                                .blobs(
                                        reading.head(),
                                        review.files().stream()
                                                .filter(file -> !"D".equals(file.status()))
                                                .map(file -> file.path())
                                                .toList()));
        return review.files().stream()
                .map(
                        file -> {
                            final DeliveredOrigins.Origin origin = origins.get(file.path());
                            return file(file, origin == null ? null : origin(origin));
                        })
                .toList();
    }

    /** One changed file, as a review and a merge show it, with what was handed in as it, if any. */
    static ReviewFile file(final ReviewRanking.File file, final @Nullable DeliveredOrigin origin) {
        return ReviewFile.builder()
                .path(file.path())
                .status(file.status())
                .added(file.added())
                .removed(file.removed())
                .addedIgnoringLineEndings((long) file.addedIgnoringLineEndings())
                .removedIgnoringLineEndings((long) file.removedIgnoringLineEndings())
                .rank(file.rank().name())
                .reason(file.reason())
                .origin(origin)
                .build();
    }

    private static DeliveredOrigin origin(final DeliveredOrigins.Origin origin) {
        return DeliveredOrigin.builder()
                .kind(origin.kind())
                .name(origin.name())
                .by(origin.by())
                .at(origin.at())
                .sha256(origin.sha256())
                .from(origin.from())
                .build();
    }

    /** The repository a call names as the gate is opened for it, "" for the project's own. */
    private static String repositoryName(final @Nullable String repository) {
        return repository == null ? "" : repository;
    }

    /**
     * Pushes to the central repository, its progress sent only to a caller that streams.
     *
     * @param push The push.
     * @param answers Where its progress and its result go.
     * @throws IOException If the caller is gone.
     */
    static void pushToCentral(
            final GatheredPush push, final Answers<? super PushToCentralAnswer> replies)
            throws IOException {
        try {
            final var result =
                    push.run(
                            (repository, stage) -> {
                                if (replies.streaming())
                                    replies.more(
                                            PushToCentralAnswer.builder()
                                                    .repository(repository)
                                                    .stage(stage)
                                                    .build());
                            },
                            () -> !replies.streaming() || replies.open());
            replies.last(
                    PushToCentralAnswer.builder()
                            .pushed(result.pushed())
                            .upToDate(result.upToDate())
                            .build());
        } catch (HostGatherRefusal ex) {
            throw GateRefusals.gathered(ex);
        } catch (RuntimeException ex) {
            // The server otherwise answers with the exception's message, which may hold a child
            // process's secret.
            throw GateRefusals.gatheredUnexpectedly();
        }
    }

    @Override
    public CredentialTryPushAnswer credentialTryPush(final Call<CredentialTryPushRequest> call) {
        final CredentialTryPushRequest request = call.request();
        final String source = request.source();
        if (!source.equals("AGENT") && !source.equals("FILE")) {
            throw new Failed("source must be AGENT or FILE");
        }
        final PoreloContext context = parts.context();
        final Project project = GateSupport.byName(context, request.project());
        final Repository repository =
                GateSupport.repository(project, repositoryName(request.repository()));
        final String upstream = repository.upstream();
        if (upstream == null) {
            throw new Failed("This repository has no upstream.");
        }
        final GitGate gate = GateSupport.gate(context, project, repository, null, null);
        final Map<String, Object> trial =
                PushCredentialHelp.tryPush(
                        context,
                        gate.mirror(),
                        upstream,
                        request.refspec(),
                        "AGENT".equals(source),
                        request.id());
        return CredentialTryPushAnswer.builder()
                .accepted(Boolean.TRUE.equals(trial.get("accepted")))
                .fingerprint(String.valueOf(trial.get("fingerprint")))
                .message(String.valueOf(trial.get("message")))
                .build();
    }

    @Override
    public PendingAnswer pending(final Call<PendingRequest> call) {
        final PoreloContext context = parts.context();
        final PendingRequest request = call.request();
        final GateAddress address =
                new GateAddress(request.project(), request.upstream(), request.repository());
        final GitGate gate = GateOpening.opened(address, context);
        final PendingAnswer.Builder answer =
                PendingAnswer.builder()
                        .mirror(gate.mirror().toString())
                        .mode(gate.mode().name().toLowerCase(Locale.ROOT));
        if (!GateSupport.holds(gate)) {
            // No mirror, so nothing waits; the mode and path are what a start makes.
            return answer.seededFrom("").pending(List.of()).build();
        }
        final Instant now = Instant.now();
        final Set<String> upstreamHas = GateOpening.alreadyUpstream(address, context);
        final Project project = GateOpening.project(request.project(), context);
        final Repository repository = GateSupport.repository(project, address.repositoryName());
        final List<PendingPush> waiting =
                gate.pendingDetail().stream()
                        .map(
                                push -> {
                                    final PendingPush.Builder row =
                                            PendingPush.builder()
                                                    .name(push.name())
                                                    .commit(push.commit())
                                                    .subject(push.subject())
                                                    .waiting(push.lagText(now))
                                                    .at(push.at().toString())
                                                    // Read in a person's own clone, over their
                                                    // ssh: the line to paste. Nothing runs the
                                                    // work.
                                                    .fetch(
                                                            WaitingFetch.of(
                                                                    gate.mirror(), push.name()))
                                                    .alreadyUpstream(
                                                            upstreamHas.contains(push.name()))
                                                    // What the gate decided when it arrived, so an
                                                    // unsigned push is seen as one before
                                                    // approval.
                                                    .arrival(
                                                            ArrivalVerdicts.of(
                                                                    context,
                                                                    request.project(),
                                                                    push.name(),
                                                                    push.commit()))
                                                    .target(
                                                            WorkTargets.ofWaiting(
                                                                    context,
                                                                    project,
                                                                    repository,
                                                                    push.name()));
                                    final TaskProtection held =
                                            ArrivalVerdicts.protection(
                                                    context,
                                                    request.project(),
                                                    push.name(),
                                                    push.commit());
                                    row.runtime(held.runtime())
                                            .lacks(held.lacks())
                                            .weaker(held.weaker());
                                    // Who made its head, for the reviewer to judge; only of the
                                    // commit this row names, as a push in between moves the ref.
                                    final GitGate.Made head = gate.madeHead(push.name());
                                    if (head != null && head.commit().equals(push.commit())) {
                                        row.author(head.author())
                                                .committer(head.committer())
                                                .trailers(head.trailers())
                                                .message(head.message());
                                    }
                                    return row.build();
                                })
                        .toList();
        final String seededFrom = gate.seededFrom();
        return answer.seededFrom(seededFrom == null ? "" : seededFrom).pending(waiting).build();
    }

    /** The rest of a review too large for one answer, page by page, read as Review read it. */
    @Override
    public ReviewPageAnswer reviewPage(final Call<ReviewPageRequest> call) {
        return withinLimit(() -> call.request().name(), () -> reviewedPage(call));
    }

    private ReviewPageAnswer reviewedPage(final Call<ReviewPageRequest> call) {
        final PoreloContext context = parts.context();
        final GateAsked.Page page = GateAsked.page(call);
        final ReviewPageRequest request = page.request();
        final GitGate gate =
                GateOpening.gate(
                        new GateAddress(
                                request.project(), request.upstream(), request.repository()),
                        context);
        final String name = request.name();
        final String base = page.base();
        final Reading reading =
                new Reading(
                        gate,
                        name,
                        gate.pendingWork(name),
                        base == null ? null : gate.namedBase(base),
                        null,
                        request.ignoreLineEndings(),
                        ciPaths(request.project(), context),
                        null);
        final String commit = request.commit().strip();
        if (!reading.head().commit().equals(commit)) {
            // Every page is of the commit Review answered, as Approve forwards only it.
            throw new MovedSinceReview(reading.name(), commit, reading.head().commit());
        }
        return switch (page.part()) {
            case FILES ->
                    ReviewPages.files(
                            files(
                                    request.project(),
                                    context,
                                    reading,
                                    parts.reviews().review(reading.key(), reading::ranked)),
                            request.from());
            case COMMITS -> ReviewPages.commits(commits(reading), request.from());
            case LOG ->
                    ReviewPages.log(
                            reading.gate().log(reading.head(), reading.against()), request.from());
            case DIFF ->
                    ReviewPages.diff(
                            parts.reviews().review(reading.key(), reading::ranked).patch(),
                            request.from());
        };
    }

    @Override
    public ReviewAnswer review(final Call<ReviewRequest> call) {
        return withinLimit(() -> call.request().name(), () -> reviewed(call));
    }

    private ReviewAnswer reviewed(final Call<ReviewRequest> call) {
        final PoreloContext context = parts.context();
        final ReviewRequest request = call.request();
        final Reading reading = reading(request, context);
        final GitGate gate = reading.gate();
        final String name = reading.name();
        final GitGate.Waiting head = reading.head();
        final String against = reading.against();
        final ReviewRanking.Review review = reading.ranked();
        parts.reviews().keep(reading.key(), review);
        final String project = GateOpening.project(request.project(), context).name();
        final ReviewText.Instruction asked = ReviewText.instruction(context.paths(), project, name);
        // An adapter that gave no describe leaves its CI files unranked: said, never dropped.
        final List<String> warnings = new ArrayList<>(ForgeFactsView.reused(context).warnings());
        final String unacceptedBase = reading.unacceptedBase();
        if (unacceptedBase != null) {
            warnings.add(unacceptedBase);
        }
        final List<String> outside =
                GateApproving.outside(context, request.project(), gate, name, head.commit());
        final String prompt = asked.prompt() == null ? "" : asked.prompt();
        final TaskProtection held =
                ArrivalVerdicts.protection(context, project, name, head.commit());
        final ReviewAnswer whole =
                ReviewAnswer.builder()
                        .commit(head.commit())
                        .base(against == null ? "" : against)
                        .baseBranch(reading.baseBranch())
                        .diff(review.patch())
                        .log(gate.log(head, against))
                        .commits(commits(reading))
                        .files(files(request.project(), context, reading, review))
                        .asked(asked.found() ? prompt : null)
                        .arrival(ArrivalVerdicts.of(context, project, name, head.commit()))
                        .runtime(held.runtime())
                        .lacks(held.lacks())
                        .weaker(held.weaker())
                        .warnings(warnings.isEmpty() ? null : warnings)
                        .outsideSources(outside.isEmpty() ? null : outside)
                        .build();
        return ReviewCut.fitted(
                whole,
                name,
                against == null ? "" : against,
                reviewCommand(request, context, name, against, head.commit()),
                AnswerSize.MOST);
    }

    /**
     * Forwards a reviewed push onto a branch of its upstream and keeps the end for its task.
     *
     * @param request The call, read.
     * @param context This machine.
     * @param caller Who approves, as the event log names them.
     * @return The reply.
     */
    static ApproveAnswer approve(
            final ApproveRequest request, final PoreloContext context, final Caller caller) {
        // The single call that sends anything anywhere, and it makes the caller name
        // where.
        final GitGate gate =
                GateOpening.gateOf(
                        new GateAddress(
                                request.project(), request.upstream(), request.repository()),
                        request.name(),
                        context);
        final String name = request.name();
        final String commit = request.commit() == null ? "" : request.commit().strip();
        if (commit.isEmpty()) {
            // Refused first as the approval would be - a mistyped name, an offline
            // project, no upstream - so the commit offered is one that can go.
            final GitGate.Waiting waiting = gate.approvable(name);
            throw new CommitNotNamed(name, waiting.commit());
        }
        final String branch = approvalBranch(request, context);
        final GateApproving.Approved approved;
        try {
            approved =
                    GateApproving.of(context)
                            .approve(
                                    new GateApproving.Request(
                                            request.project(),
                                            gate,
                                            name,
                                            branch,
                                            commit,
                                            Boolean.TRUE.equals(request.signed()),
                                            GateCaller.DAEMON,
                                            caller));
        } catch (org.fuin.porelo.app.model.PushRefused ex) {
            throw GateRefusals.pushRefused(ex);
        } catch (SourcesNotReleased ex) {
            throw GateRefusals.sourcesNotReleased(name, ex);
        } catch (GateException.MovedSinceReview ex) {
            // Typed, so an interface says it in its own words and offers the review
            // again.
            throw new MovedSinceReview(name, ex.reviewed(), ex.now());
        } catch (GateException.BranchCheckedOut ex) {
            throw GateRefusals.branchCheckedOut(ex);
        } catch (GateException.BranchMoved ex) {
            throw GateRefusals.branchMoved(ex);
        } catch (GateException.BranchExists ex) {
            // Typed, so an interface offers another branch in the same dialog instead
            // of showing git's text.
            throw GateRefusals.branchExists(ex);
        }
        final IOException notKept = approved.endUnkept();
        return ApproveAnswer.builder()
                .forwarded(approved.forwarded() ? name : "")
                .branch(approved.forwarded() ? branch : "")
                .outsideSources(approved.outside().isEmpty() ? null : approved.outside())
                .pullRequest(approved.pullRequest())
                .endUnkept(notKept == null ? null : unkept("forwarded " + name, notKept))
                .sources(
                        approved.sources().isEmpty()
                                ? null
                                : GateRefusals.sources(approved.sources()))
                .build();
    }

    /**
     * Clears a push that was merged elsewhere once the upstream holds it, and keeps the end for its
     * task.
     *
     * @param request The call, read.
     * @param context This machine.
     * @return The reply.
     */
    static LandedAnswer landed(final LandedRequest request, final PoreloContext context) {
        final GitGate gate =
                GateOpening.gate(
                        new GateAddress(
                                request.project(), request.upstream(), request.repository()),
                        context);
        final String name = request.name();
        final String branch = request.branch();
        if (branch.isEmpty()) {
            throw new BranchRequired(name);
        }
        final GitGate.Landing landing = gate.landed(name, branch);
        @Nullable String endUnkept = null;
        try {
            new GateEnds(context).landed(request.project(), name, landing, branch);
        } catch (IOException ex) {
            endUnkept = unkept("cleared " + name + " as landed", ex);
        }
        return LandedAnswer.builder()
                .landed(landing.landed())
                .commit(landing.commit())
                .detail(landing.detail())
                .endUnkept(endUnkept)
                .build();
    }

    // The gate's work is done and stays done; the end the task's review reads is said missing in
    // the daemon's log and, as a sentence, in the reply, never undone or refused.
    private static String unkept(final String done, final IOException ex) {
        return FileFailure.said(done + ", and its end could not be kept for the task", ex);
    }

    /**
     * Discards a waiting push and tells the task it came from, with the push's open review threads.
     *
     * @param request The call, read.
     * @param context This machine.
     * @param store The review's threads.
     * @param writer Writes the open ones as SARIF.
     * @param caller Who rejects, as the event log names them.
     * @return The reply.
     */
    static RejectAnswer reject(
            final RejectRequest request,
            final PoreloContext context,
            final ReviewStore store,
            final ReviewWriter writer,
            final Caller caller) {
        final GitGate gate =
                GateOpening.gate(
                        new GateAddress(
                                request.project(), request.upstream(), request.repository()),
                        context);
        final String name = request.name();
        // The repository the gate was opened for: the review's threads belong to its push.
        final Project project = GateOpening.project(request.project(), context);
        final GateRejecting.Answer answer;
        try {
            answer =
                    GateRejecting.of(context, store, writer)
                            .reject(
                                    new GateRejecting.Request(
                                            project,
                                            GateSupport.repository(
                                                    project, repositoryName(request.repository())),
                                            gate,
                                            name,
                                            request.reviewed(),
                                            Boolean.TRUE.equals(request.force()),
                                            GateAsked.named(request.reason()),
                                            GateCaller.DAEMON,
                                            caller));
        } catch (GateException.NewerPushWaits ex) {
            // Typed, so an interface says nothing was discarded and offers the review again.
            throw GateRefusals.newerPushWaits(name, ex);
        }
        if (!(answer instanceof GateRejecting.Discarded discarded)) {
            throw new AlreadyUpstream(name);
        }
        final PushRejection.Outcome outcome = discarded.outcome();
        final IOException notKept = outcome.unkept();
        return RejectAnswer.builder()
                .rejected(name)
                .told(outcome.told())
                .endUnkept(notKept == null ? null : unkept("discarded " + name, notKept))
                .build();
    }

    /**
     * Keeps a comment of the owner account on a waiting push: a task never reaches this. What the
     * review's records refuse is answered by the contract's name before any check runs or anything
     * is written.
     */
    @Override
    public CommentAnswer comment(final Call<CommentRequest> call) {
        final CommentRequest request = call.request();
        final int start = GateAsked.line(request.startLine(), "startLine");
        final int end = GateAsked.line(request.endLine(), "endLine");
        // An empty replacement is one: it proposes taking the lines out.
        final String replacement = request.replacement();
        final Push push =
                reviewed(request.project(), request.repository(), request.name(), request.commit());
        final Side side;
        try {
            side = Side.named(request.side());
        } catch (IllegalArgumentException ex) {
            throw refused(new ReviewRefusal(ReviewError.ANCHOR_OUTSIDE_BLOB, null), push);
        }
        if (start < 1 || end < start) {
            throw refused(new ReviewRefusal(ReviewError.ANCHOR_OUTSIDE_BLOB, null), push);
        }
        if (request.path().isBlank()) {
            throw refused(new ReviewRefusal(ReviewError.TEXT_REFUSED, "path: empty"), push);
        }
        if (request.text().isBlank()) {
            throw refused(new ReviewRefusal(ReviewError.TEXT_REFUSED, "empty"), push);
        }
        if (replacement != null && side == Side.OLD) {
            throw refused(new ReviewRefusal(ReviewError.OLD_SIDE_FIX, null), push);
        }
        final Kept kept =
                kept(
                        push,
                        new ReviewComment(
                                new LineAnchor(request.path(), side, start, end),
                                new Body(request.text()),
                                replacement == null ? null : new Suggestion(replacement)),
                        GateAsked.named(request.id()));
        return CommentAnswer.builder().guid(kept.guid()).thread(kept.thread()).build();
    }

    @Override
    public ReplyAnswer reply(final Call<ReplyRequest> call) {
        final ReplyRequest request = call.request();
        final Push push =
                reviewed(request.project(), request.repository(), request.name(), request.commit());
        if (request.thread().isBlank()) {
            throw refused(new ReviewRefusal(ReviewError.NO_SUCH_THREAD, null), push);
        }
        final Kept kept =
                kept(
                        push,
                        new ReviewReply(request.thread(), new Body(request.text())),
                        GateAsked.named(request.id()));
        return ReplyAnswer.builder().guid(kept.guid()).thread(kept.thread()).build();
    }

    @Override
    public CommentsAnswer comments(final Call<CommentsRequest> call) {
        final CommentsRequest request = call.request();
        final Push push = waiting(request.project(), request.repository(), request.name());
        final ReviewWriter.Page page;
        try {
            page =
                    parts.comments()
                            .writer()
                            .page(
                                    push,
                                    parts.comments().store().threads(push),
                                    GateAsked.named(request.cursor()));
        } catch (ReviewRefused ex) {
            throw refused(ex.refusal(), push);
        }
        return CommentsAnswer.builder().sarif(page.sarif()).cursor(page.next()).build();
    }

    @Override
    public ResolveThreadAnswer resolveThread(final Call<ResolveThreadRequest> call) {
        final ResolveThreadRequest request = call.request();
        final Push push = waiting(request.project(), request.repository(), request.name());
        final ReviewThread thread;
        try {
            // Only the thread's state: no finding is cleared, no approval changed.
            thread =
                    parts.comments()
                            .store()
                            .state(
                                    push,
                                    request.thread(),
                                    Boolean.TRUE.equals(request.reopen())
                                            ? ThreadState.OPEN
                                            : ThreadState.RESOLVED,
                                    // Never offered to a task: the owner account's.
                                    Origin.of(new OwnerAccount()));
        } catch (ReviewRefused ex) {
            throw refused(ex.refusal(), push);
        }
        return ResolveThreadAnswer.builder()
                .thread(thread.id())
                .state(thread.state().name().toLowerCase(Locale.ROOT))
                .build();
    }

    @Override
    public ReviewSummaryAnswer reviewSummary(final Call<ReviewSummaryRequest> call) {
        final ReviewSummaryRequest request = call.request();
        // Counts of the commit the caller read, never of one the push moved to since.
        final ReviewCounts.Counts counts =
                parts.comments()
                        .counts()
                        .of(
                                reviewed(
                                        request.project(),
                                        request.repository(),
                                        request.name(),
                                        request.commit()));
        return ReviewSummaryAnswer.builder()
                .openFindings(counts.openFindings())
                .openThreads(counts.openThreads())
                .runs(
                        counts.runs().stream()
                                .map(
                                        run ->
                                                ReviewRun.builder()
                                                        .name(run.name())
                                                        .completeness(run.completeness().word())
                                                        .findings(run.findings())
                                                        .build())
                                .toList())
                .build();
    }

    /** What is open at a place and its decision, read anew at each call. */
    @Override
    public ReviewOpenAnswer reviewOpen(final Call<ReviewOpenRequest> call) {
        final GateAsked.Open asked = GateAsked.open(call);
        final ReviewOpen.Answer answer;
        try {
            answer = parts.open().answer(asked.project(), asked.place(), asked.task());
        } catch (ReviewOpen.Refused ex) {
            throw GateRefusals.place(ex.error(), ex.fields());
        } catch (RuntimeException ex) {
            // The gate, its records or the ends could not be read: a typed refusal, never the
            // server's generic error. Their text names local paths and stays out of the answer.
            throw new PlaceUnreadable(
                    "Unreachable", "the gate's records of that push could not be read");
        }
        return ReviewOpenAnswer.builder()
                .pullRequest(answer.pullRequest())
                .head(answer.head())
                .decision(answer.decision().name())
                .rejectedBy(answer.rejectedBy())
                .mergedCommit(answer.mergedCommit())
                .mergedHead(answer.mergedHead())
                .decisionSince(answer.decisionSince())
                .points(
                        answer.points().stream()
                                .map(
                                        point -> {
                                            final Integer line = point.line();
                                            return OpenPoint.builder()
                                                    .thread(point.thread())
                                                    .path(point.path())
                                                    .line(
                                                            line == null
                                                                    ? null
                                                                    : (Long) line.longValue())
                                                    .lastBy(point.lastBy())
                                                    .lastAt(point.lastAt())
                                                    .build();
                                        })
                                .toList())
                .findings(answer.findings())
                .held(answer.held())
                .complete(answer.complete())
                .reason(answer.reason())
                .version(answer.version())
                .build();
    }

    @Override
    public HeldItemsAnswer heldItems(final Call<HeldItemsRequest> call) {
        final HeldItemsRequest request = GateAsked.held(call);
        final String task = GateAsked.named(request.task());
        // Every task's listing passes a journal that cannot be read and names it, so one damaged
        // journal never hides every other task's items.
        final ReviewHolds.Undecided undecided =
                task == null
                        ? parts.holds().everyUndecided()
                        : new ReviewHolds.Undecided(parts.holds().undecided(task), List.of());
        final HeldItemRows.Page page;
        try {
            page = HeldItemRows.page(undecided.items(), task, GateAsked.named(request.cursor()));
        } catch (ReviewRefused ex) {
            throw refused(ex.refusal(), null);
        }
        return HeldItemsAnswer.builder()
                .items(page.items().stream().map(HeldItems::item).toList())
                .cursor(page.next())
                .unreadable(undecided.unreadable().isEmpty() ? null : undecided.unreadable())
                .build();
    }

    @Override
    public HeldItemFileAnswer heldItemFile(final Call<HeldItemFileRequest> call) {
        final HeldItemFileRequest request = GateAsked.file(call);
        return HeldItemFiles.answer(
                parts.holds(), parts.mirrors(), parts.context().limits(), request);
    }

    @Override
    public DecideItemAnswer decideItem(final Call<DecideItemRequest> call) {
        final DecideItemRequest request = GateAsked.decided(call);
        final Decision decision = GateAsked.decision(request);
        try {
            parts.holds().decide(request.task(), request.id(), request.digest(), decision);
        } catch (HoldRefused ex) {
            throw GateRefusals.hold(ex);
        } catch (IllegalArgumentException ex) {
            // A decision for the other direction.
            throw new InvalidParameter("decision");
        }
        if (decision == Decision.RELEASE) {
            call.afterAnswer(parts.released());
        }
        return new DecideItemAnswer();
    }

    @Override
    public EditItemAnswer editItem(final Call<EditItemRequest> call) {
        final EditItemRequest request = GateAsked.edited(call);
        final Held changed;
        try {
            changed =
                    parts.holds()
                            .edit(
                                    request.task(),
                                    request.id(),
                                    request.digest(),
                                    new Body(request.text()));
        } catch (HoldRefused ex) {
            throw GateRefusals.hold(ex);
        } catch (ReviewRefused ex) {
            throw GateRefusals.review(ex.refusal(), null);
        } catch (IllegalArgumentException ex) {
            // An incoming item, or a resolve, which has no text.
            throw new InvalidParameter("id");
        }
        return new EditItemAnswer(HeldItems.item(changed));
    }

    /** Keeps an item from the owner account. */
    private Kept kept(final Push push, final ReviewItem item, final @Nullable String id) {
        try {
            return parts.comments().intake().take(new OwnerAccount(), push, item, id);
        } catch (ReviewRefused ex) {
            throw refused(ex.refusal(), push);
        }
    }

    /** The push a call names, as it waits now; an empty repository names none. */
    private Push waiting(final String project, final String repository, final String name) {
        try {
            return parts.comments().pushes().waiting(project, GateAsked.named(repository), name);
        } catch (ReviewRefused ex) {
            throw refused(ex.refusal(), null);
        }
    }

    /** The push a call names, refused when it moved past the commit the caller reviewed. */
    private Push reviewed(
            final String project,
            final String repository,
            final String name,
            final String reviewed) {
        final Push push = waiting(project, repository, name);
        final String commit = reviewed.strip();
        if (!push.head().equals(commit)) {
            // A comment's lines are of the commit the caller read; on another they point elsewhere.
            throw new MovedSinceReview(push.name(), commit, push.head());
        }
        return push;
    }

    private static ContractException refused(
            final ReviewRefusal refusal, final @Nullable Push push) {
        return GateRefusals.review(refusal, push);
    }

    /**
     * Streams observations on the caller's connection, with an injectable wait for deterministic
     * tests. A snapshot that does not fit one message is paged as a reading of its own.
     */
    static void watchPullRequests(
            ProjectQuestion take,
            Function<List<HostPullRequestReader.Pull>, HostPullRequestReader.Round> scan,
            PullRequestPages pages,
            String project,
            Answers<? super WatchPullRequestsAnswer> replies,
            Runnable pause)
            throws IOException {
        takePullRequestProject(take);
        List<HostPullRequestReader.Pull> previous = List.of();
        PullRequestPages.Snapshot last = null;
        while (replies.open()) {
            final var before = previous;
            final var round = pullRequestRound(() -> scan.apply(before));
            final var snapshot = PullRequestPages.Snapshot.of(round);
            if (!replies.streaming()) {
                replies.last(watched(pages.first(project, snapshot)));
                return;
            }
            // Compared by its rows: a paged reply names a new reading each time it is made.
            if (!snapshot.equals(last)) {
                replies.more(watched(pages.first(project, snapshot)));
                last = snapshot;
            }
            // Open and kept rows survive a round: each confirmed terminal row is sent once, and a
            // refused repository's rows are confirmed once it answers again.
            previous = Stream.concat(round.open().stream(), round.kept().stream()).toList();
            pause.run();
        }
    }

    /** A watch's snapshot is what PullRequests answers for the same reading. */
    private static WatchPullRequestsAnswer watched(final PullRequestsAnswer snapshot) {
        return WatchPullRequestsAnswer.builder()
                .pullRequests(snapshot.pullRequests())
                .ended(snapshot.ended())
                .refused(snapshot.refused())
                .paged(snapshot.paged())
                .build();
    }

    @FunctionalInterface
    interface ProjectQuestion {
        void take() throws ProjectTaking.Refused;
    }

    /**
     * Takes a project for a pull-request read only where the host carries it for this person and no
     * start placed it yet: any other name goes to the read's own refusal, untaken, so a read never
     * fetches what is not this person's, nor says a fetch's words.
     *
     * @param carried Whether to take; it refuses as the read would where the host withholds it.
     * @param take The take.
     * @return The question a read asks first.
     */
    static ProjectQuestion takingWhereCarried(BooleanSupplier carried, ProjectQuestion take) {
        return () -> {
            final boolean takes;
            try {
                takes = carried.getAsBoolean();
            } catch (HostPullRequestReader.Refused ex) {
                throw GateRefusals.pullRequests(ex);
            }
            if (takes) {
                take.take();
            }
        };
    }

    private static void takePullRequestProject(ProjectQuestion take) {
        try {
            take.take();
        } catch (ProjectTaking.Refused ex) {
            throw GateRefusals.pullRequests(ex);
        }
    }

    static PullRequestsAnswer pullRequestReply(
            ProjectQuestion take,
            Supplier<HostPullRequestReader.Round> read,
            PullRequestPages pages,
            String project) {
        takePullRequestProject(take);
        return pages.first(project, pullRequestRound(read));
    }

    /** Maps the reader's safe named outcomes without letting forge words become wire errors. */
    static HostPullRequestReader.Round pullRequestRound(
            Supplier<HostPullRequestReader.Round> read) {
        try {
            return read.get();
        } catch (HostPullRequestReader.MissingToken ex) {
            throw GateRefusals.missingToken(ex);
        } catch (HostPullRequestReader.Refused ex) {
            throw GateRefusals.pullRequests(ex);
        }
    }

    /**
     * Returns the branch a call approves onto: the one named, else the task's own, as {@code porelo
     * gate approve} chooses it.
     *
     * @param request The approval, read.
     * @param context The machine.
     * @return The branch.
     * @throws BranchRefused For a named branch the pattern does not accept.
     * @throws BranchRequired When the task's own is not known.
     */
    static String approvalBranch(final ApproveRequest request, final PoreloContext context) {
        final Project project = GateOpening.project(request.project(), context);
        try {
            return ApprovalBranch.of(
                    context,
                    project,
                    // As the gate is opened, so both judge one repository.
                    GateSupport.repository(project, repositoryName(request.repository())),
                    request.name(),
                    // An empty branch names none: the task's own.
                    GateAsked.named(request.branch()));
        } catch (ApprovalBranch.Refused ex) {
            throw GateRefusals.branchRefused(ex);
        } catch (ProjectException ex) {
            throw new BranchRequired(request.name());
        }
    }
}
