package org.fuin.porelo.daemon;

import java.util.List;
import org.fuin.porelo.app.gate.ApproveRequest;
import org.fuin.porelo.app.gate.ArrivalsRequest;
import org.fuin.porelo.app.gate.CommentRequest;
import org.fuin.porelo.app.gate.CommentsRequest;
import org.fuin.porelo.app.gate.CredentialTryPushRequest;
import org.fuin.porelo.app.gate.DecideItemRequest;
import org.fuin.porelo.app.gate.HeldItemsRequest;
import org.fuin.porelo.app.gate.LandedRequest;
import org.fuin.porelo.app.gate.PendingBundleRequest;
import org.fuin.porelo.app.gate.PendingRequest;
import org.fuin.porelo.app.gate.PullRequestsPageRequest;
import org.fuin.porelo.app.gate.PullRequestsRequest;
import org.fuin.porelo.app.gate.PushToCentralRequest;
import org.fuin.porelo.app.gate.RejectRequest;
import org.fuin.porelo.app.gate.ReplyRequest;
import org.fuin.porelo.app.gate.ResolveThreadRequest;
import org.fuin.porelo.app.gate.ReviewOpenRequest;
import org.fuin.porelo.app.gate.ReviewPageRequest;
import org.fuin.porelo.app.gate.ReviewRequest;
import org.fuin.porelo.app.gate.ReviewSummaryRequest;
import org.fuin.porelo.app.gate.VerifyCommitSignatureRequest;
import org.fuin.porelo.app.gate.WatchPullRequestsRequest;
import org.fuin.porelo.daemon.TypedMethods.RequestType;

/** The requests of the contract part 35-gate read as records, each with its record and reading. */
final class GateRequests {

    static final RequestType<PushToCentralRequest> PUSH_TO_CENTRAL =
            new RequestType<>(
                    "PushToCentral", PushToCentralRequest.class, PushToCentralRequest::from);
    static final RequestType<PullRequestsRequest> PULL_REQUESTS =
            new RequestType<>("PullRequests", PullRequestsRequest.class, PullRequestsRequest::from);
    static final RequestType<PullRequestsPageRequest> PULL_REQUESTS_PAGE =
            new RequestType<>(
                    "PullRequestsPage",
                    PullRequestsPageRequest.class,
                    PullRequestsPageRequest::from);
    static final RequestType<WatchPullRequestsRequest> WATCH_PULL_REQUESTS =
            new RequestType<>(
                    "WatchPullRequests",
                    WatchPullRequestsRequest.class,
                    WatchPullRequestsRequest::from);

    static final RequestType<PendingRequest> PENDING =
            new RequestType<>("Pending", PendingRequest.class, PendingRequest::from);
    static final RequestType<ReviewRequest> REVIEW =
            new RequestType<>("Review", ReviewRequest.class, ReviewRequest::from);
    static final RequestType<ReviewPageRequest> REVIEW_PAGE =
            new RequestType<>("ReviewPage", ReviewPageRequest.class, ReviewPageRequest::from);
    static final RequestType<ApproveRequest> APPROVE =
            new RequestType<>("Approve", ApproveRequest.class, ApproveRequest::from);
    static final RequestType<PendingBundleRequest> PENDING_BUNDLE =
            new RequestType<>(
                    "PendingBundle", PendingBundleRequest.class, PendingBundleRequest::from);
    static final RequestType<LandedRequest> LANDED =
            new RequestType<>("Landed", LandedRequest.class, LandedRequest::from);
    static final RequestType<RejectRequest> REJECT =
            new RequestType<>("Reject", RejectRequest.class, RejectRequest::from);
    static final RequestType<NoRequest> ADAPTERS = NoRequest.type("Adapters");
    static final RequestType<CommentRequest> COMMENT =
            new RequestType<>("Comment", CommentRequest.class, CommentRequest::from);
    static final RequestType<ReplyRequest> REPLY =
            new RequestType<>("Reply", ReplyRequest.class, ReplyRequest::from);
    static final RequestType<CommentsRequest> COMMENTS =
            new RequestType<>("Comments", CommentsRequest.class, CommentsRequest::from);
    static final RequestType<ResolveThreadRequest> RESOLVE_THREAD =
            new RequestType<>(
                    "ResolveThread", ResolveThreadRequest.class, ResolveThreadRequest::from);
    static final RequestType<ReviewSummaryRequest> REVIEW_SUMMARY =
            new RequestType<>(
                    "ReviewSummary", ReviewSummaryRequest.class, ReviewSummaryRequest::from);
    static final RequestType<ReviewOpenRequest> REVIEW_OPEN =
            new RequestType<>("ReviewOpen", ReviewOpenRequest.class, ReviewOpenRequest::from);
    static final RequestType<HeldItemsRequest> HELD_ITEMS =
            new RequestType<>("HeldItems", HeldItemsRequest.class, HeldItemsRequest::from);
    static final RequestType<DecideItemRequest> DECIDE_ITEM =
            new RequestType<>("DecideItem", DecideItemRequest.class, DecideItemRequest::from);
    static final RequestType<CredentialTryPushRequest> CREDENTIAL_TRY_PUSH =
            new RequestType<>(
                    "CredentialTryPush",
                    CredentialTryPushRequest.class,
                    CredentialTryPushRequest::from);
    static final RequestType<ArrivalsRequest> ARRIVALS =
            new RequestType<>("Arrivals", ArrivalsRequest.class, ArrivalsRequest::from);
    static final RequestType<VerifyCommitSignatureRequest> VERIFY_COMMIT_SIGNATURE =
            new RequestType<>(
                    "VerifyCommitSignature",
                    VerifyCommitSignatureRequest.class,
                    VerifyCommitSignatureRequest::from);

    /** Every method of the part read as a record, in the contract's order. */
    static final List<RequestType<?>> ALL =
            List.of(
                    PUSH_TO_CENTRAL,
                    PULL_REQUESTS,
                    PULL_REQUESTS_PAGE,
                    WATCH_PULL_REQUESTS,
                    PENDING,
                    REVIEW,
                    REVIEW_PAGE,
                    APPROVE,
                    PENDING_BUNDLE,
                    LANDED,
                    REJECT,
                    COMMENT,
                    REPLY,
                    COMMENTS,
                    RESOLVE_THREAD,
                    REVIEW_SUMMARY,
                    REVIEW_OPEN,
                    HELD_ITEMS,
                    DECIDE_ITEM,
                    ADAPTERS,
                    CREDENTIAL_TRY_PUSH,
                    ARRIVALS,
                    VERIFY_COMMIT_SIGNATURE);

    private GateRequests() {}
}
