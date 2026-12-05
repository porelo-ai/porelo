package org.fuin.porelo.ecosystem.api;

import java.util.List;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.adapter.ServiceContract.Function;

/** The build-tool service's functions and their methods, as data. */
public final class EcosystemContracts {

    /** The build-tool service, using the Ecosystem contract at version 4. */
    public static final ServiceContract BUILD_TOOL =
            new ServiceContract(
                    "build-tool",
                    "Ecosystem",
                    4,
                    List.of(
                            Function.mandatory("detect", "Detect"),
                            Function.mandatory("configure", "Configure"),
                            Function.optional("resolve", "Resolve"),
                            Function.optional("offered-credentials", "OfferedCredentials"),
                            Function.optional("offered-secret", "OfferedSecret")));

    /** The services a build-tool executable may describe. */
    public static final List<ServiceContract> KNOWN = List.of(BUILD_TOOL);

    private EcosystemContracts() {
        throw new UnsupportedOperationException("Constants");
    }
}
