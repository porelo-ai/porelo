package org.fuin.porelo.wire.adapter;

import java.util.List;
import org.fuin.porelo.wire.adapter.ServiceContract.Function;

/**
 * The message filter's contract as data. A filter is a command-line adapter, not a varlink one:
 * Porelo finds it in the catalog of installed adapters as the one that offers the service {@value
 * #SERVICE}, and runs its executable with the arguments each function names.
 */
public final class FilterContract {

    /** The service's name, as a describe gives it. */
    public static final String SERVICE = "filter";

    /**
     * The filter service, version 1: {@code mailbox} screens a mailbox's mail, {@code inbound}
     * screens inbound text, {@code screen} screens the staged text files named on its command line.
     * All three are mandatory, so that screening never quietly falls back to none.
     */
    public static final ServiceContract FILTER =
            new ServiceContract(
                    SERVICE,
                    "Filter",
                    1,
                    List.of(
                            Function.mandatory("mailbox"),
                            Function.mandatory("inbound"),
                            Function.mandatory("screen")));

    private FilterContract() {
        throw new UnsupportedOperationException("Utility class");
    }
}
