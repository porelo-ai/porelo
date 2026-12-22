package org.fuin.porelo.app.mailbox;

import java.util.List;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.messaging.transport.TransportContract;

/** The executable transport contract described in the transport implementer's guide. */
public final class TransportContracts {
    static final Contract TRANSPORT = TransportContract.CONTRACT;

    /** The contracts a transport may follow. */
    public static final List<Contract> KNOWN = List.of(TRANSPORT);

    private TransportContracts() {}
}
