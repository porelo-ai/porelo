package org.fuin.porelo.build.api;

import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.wire.adapter.AdapterDescription;

/**
 * A service an adapter built on porelo-build-api serves beyond Porelo's own: its contract and the
 * routes of its calls. Porelo's {@link BuildServer} checks the describe against Porelo's contracts
 * and these, and serves the routes when the describe names the service.
 */
public interface ExtraService {

    /**
     * Returns the service's contract. It is asked before the routes, without a server and in the
     * {@code describe} mode too, since the describe is checked against it.
     *
     * @return The contract, as generated; neither its service nor its contract name may be one of
     *     Porelo's own or of another extra service.
     */
    Contract contract();

    /**
     * Returns the routes of the service's calls. {@link BuildServer} answers {@code NotSupported}
     * itself for a function the describe leaves out, so no handler has to check it.
     *
     * @param description The adapter's checked describe, which names the service.
     * @return The routes, of the contract {@link #contract()} returns.
     */
    ContractRoutes routes(AdapterDescription description);
}
