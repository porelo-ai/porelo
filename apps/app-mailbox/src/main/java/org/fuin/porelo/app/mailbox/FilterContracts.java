package org.fuin.porelo.app.mailbox;

import java.util.List;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.messaging.filter.FilterContract;

/**
 * The executable filter contract: the three functions a message filter offers, all mandatory, so a
 * filter that lacks one is refused as a whole and screening can never quietly fall back to none.
 */
public final class FilterContracts {
    static final Contract FILTER = FilterContract.CONTRACT;

    /** The contracts a filter may follow. */
    public static final List<Contract> KNOWN = List.of(FILTER);

    private FilterContracts() {}
}
