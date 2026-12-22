package org.fuin.porelo.app.mailbox;

import java.util.List;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.adapter.ServiceContract.Function;

/** The executable transport contract described in the transport implementer's guide. */
public final class TransportContracts {
    static final ServiceContract TRANSPORT =
            new ServiceContract(
                    "transport",
                    "Transport",
                    1,
                    List.of(
                            Function.mandatory("send", "send"),
                            Function.optional("poll", "poll"),
                            Function.optional("receipt", "receipt"),
                            Function.optional("read", "read"),
                            Function.optional("setup", "setup"),
                            Function.optional("enroll", "enroll"),
                            Function.optional("retire", "retire"),
                            Function.optional("close", "close"),
                            Function.optional("join", "join"),
                            Function.optional("part", "part"),
                            Function.optional("members", "members"),
                            Function.optional("clear", "clear"),
                            Function.optional("settings", "settings"),
                            Function.optional("admit", "admit"),
                            Function.optional("dismiss", "dismiss")));

    /** The contracts a transport may follow. */
    public static final List<ServiceContract> KNOWN = List.of(TRANSPORT);

    private TransportContracts() {}
}
