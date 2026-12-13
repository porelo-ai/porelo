package org.fuin.porelo.daemon;

import java.util.List;
import java.util.stream.Stream;
import org.fuin.porelo.daemon.TypedMethods.RequestType;

/**
 * Every contract method whose call is read as a request record, with its record and reading.
 *
 * <p>Each contract part keeps its requests in a class of its own; this only gathers them. The
 * methods register through these, and a test compares each record with the method's parameters in
 * the contract, so a record and the contract cannot drift apart unseen.
 */
final class Requests {

    /** Every method read as a record. */
    static final List<RequestType<?>> ALL =
            Stream.of(
                            AgentRequests.ALL,
                            MachineRequests.ALL,
                            EventRequests.ALL,
                            VaultRequests.ALL,
                            TaskRequests.ALL,
                            ProjectRequests.ALL,
                            GateRequests.ALL,
                            EgressRequests.ALL,
                            MessagingRequests.ALL)
                    .flatMap(List::stream)
                    .toList();

    private Requests() {}
}
