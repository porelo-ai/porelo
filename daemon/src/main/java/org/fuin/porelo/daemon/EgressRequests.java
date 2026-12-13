package org.fuin.porelo.daemon;

import java.util.List;
import org.fuin.porelo.app.egress.DecideRequest;
import org.fuin.porelo.app.egress.EgressRequest;
import org.fuin.porelo.app.egress.NarrowTaskRequest;
import org.fuin.porelo.app.egress.ReachRequest;
import org.fuin.porelo.app.egress.SetClearanceRequest;
import org.fuin.porelo.app.egress.SetEgressRequest;
import org.fuin.porelo.app.egress.WidenTaskRequest;
import org.fuin.porelo.daemon.TypedMethods.RequestType;

/** The requests of the contract part 25-egress, each with its record and reading. */
final class EgressRequests {

    static final RequestType<NoRequest> SETS = NoRequest.type("Sets");
    static final RequestType<EgressRequest> EGRESS =
            new RequestType<>("Egress", EgressRequest.class, EgressRequest::from);
    static final RequestType<SetEgressRequest> SET_EGRESS =
            new RequestType<>("SetEgress", SetEgressRequest.class, SetEgressRequest::from);
    static final RequestType<SetClearanceRequest> SET_CLEARANCE =
            new RequestType<>("SetClearance", SetClearanceRequest.class, SetClearanceRequest::from);
    static final RequestType<NarrowTaskRequest> NARROW_TASK =
            new RequestType<>(
                    "NarrowTask",
                    NarrowTaskRequest.class,
                    EgressRefusals.scopeRequired(NarrowTaskRequest::from));
    static final RequestType<WidenTaskRequest> WIDEN_TASK =
            new RequestType<>(
                    "WidenTask",
                    WidenTaskRequest.class,
                    EgressRefusals.scopeRequired(WidenTaskRequest::from));
    static final RequestType<ReachRequest> REACH =
            new RequestType<>("Reach", ReachRequest.class, ReachRequest::from);
    static final RequestType<NoRequest> PROMPTS = NoRequest.type("Prompts");
    static final RequestType<DecideRequest> DECIDE =
            new RequestType<>("Decide", DecideRequest.class, DecideRequest::from);

    /** Every method of the part, in the contract's order. */
    static final List<RequestType<?>> ALL =
            List.of(
                    SETS,
                    EGRESS,
                    SET_EGRESS,
                    SET_CLEARANCE,
                    NARROW_TASK,
                    WIDEN_TASK,
                    REACH,
                    PROMPTS,
                    DECIDE);

    private EgressRequests() {}
}
