package org.fuin.porelo.ecosystem.api;

import java.util.List;
import org.fuin.porelo.contracts.adapter.ecosystem.EcosystemContract;
import org.fuin.porelo.contracts.base.Contract;

/** The build-tool service's contract: its version, its functions and the calls each covers. */
public final class EcosystemContracts {

    /** The build-tool service. */
    public static final Contract BUILD_TOOL = EcosystemContract.CONTRACT;

    /** The services a build-tool executable may describe. */
    public static final List<Contract> KNOWN = List.of(BUILD_TOOL);

    private EcosystemContracts() {
        throw new UnsupportedOperationException("Constants");
    }
}
