package org.fuin.porelo.app.mailbox;

import java.util.List;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.adapter.ServiceContract.Function;

/**
 * The executable filter contract: the three functions a message filter offers, all mandatory, so a
 * filter that lacks one is refused as a whole and screening can never quietly fall back to none.
 */
public final class FilterContracts {
    static final ServiceContract FILTER =
            new ServiceContract(
                    "filter",
                    "Filter",
                    1,
                    List.of(
                            Function.mandatory("mailbox", "mailbox"),
                            Function.mandatory("inbound", "inbound"),
                            Function.mandatory("screen", "screen")));

    /** The contracts a filter may follow. */
    public static final List<ServiceContract> KNOWN = List.of(FILTER);

    private FilterContracts() {}
}
