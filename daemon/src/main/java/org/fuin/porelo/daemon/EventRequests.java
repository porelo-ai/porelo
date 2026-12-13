package org.fuin.porelo.daemon;

import java.util.List;
import org.fuin.porelo.app.EventsRequest;
import org.fuin.porelo.daemon.TypedMethods.RequestType;

/** The requests of the contract part 55-events, each with its record and reading. */
final class EventRequests {

    static final RequestType<EventsRequest> EVENTS =
            new RequestType<>("Events", EventsRequest.class, EventsRequest::from);
    static final RequestType<NoRequest> VERIFY_EVENTS = NoRequest.type("VerifyEvents");

    /** Every method of the part, in the contract's order. */
    static final List<RequestType<?>> ALL = List.of(EVENTS, VERIFY_EVENTS);

    private EventRequests() {}
}
