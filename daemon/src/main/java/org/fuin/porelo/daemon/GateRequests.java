package org.fuin.porelo.daemon;

import java.util.List;
import org.fuin.porelo.app.gate.ApproveRequest;
import org.fuin.porelo.app.gate.ArrivalsRequest;
import org.fuin.porelo.app.gate.CredentialTryPushRequest;
import org.fuin.porelo.app.gate.LandedRequest;
import org.fuin.porelo.app.gate.PendingBundleRequest;
import org.fuin.porelo.app.gate.PendingRequest;
import org.fuin.porelo.app.gate.RejectRequest;
import org.fuin.porelo.app.gate.ReviewPageRequest;
import org.fuin.porelo.app.gate.ReviewRequest;
import org.fuin.porelo.app.gate.VerifyCommitSignatureRequest;
import org.fuin.porelo.daemon.TypedMethods.RequestType;

/** The requests of the contract part 35-gate read as records, each with its record and reading. */
final class GateRequests {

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
                    PENDING,
                    REVIEW,
                    REVIEW_PAGE,
                    APPROVE,
                    PENDING_BUNDLE,
                    LANDED,
                    REJECT,
                    ADAPTERS,
                    CREDENTIAL_TRY_PUSH,
                    ARRIVALS,
                    VERIFY_COMMIT_SIGNATURE);

    private GateRequests() {}
}
