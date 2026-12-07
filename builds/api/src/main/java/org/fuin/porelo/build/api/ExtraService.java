package org.fuin.porelo.build.api;

import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * A service an adapter built on porelo-build-api serves beyond Porelo's own: its contract, its IDL
 * and the registration of its methods. Porelo's {@link BuildServer} checks the describe against
 * Porelo's contracts and these, serves the interface when the describe names the service, and lets
 * the registration add its methods.
 */
public interface ExtraService {

    /**
     * Returns the service's contract.
     *
     * @return The contract; its name may not be one of Porelo's own services.
     */
    ServiceContract contract();

    /**
     * Returns the service's interface description.
     *
     * @return The IDL text of {@code contract().varlinkInterface()}, as the jar carries it.
     */
    String idl();

    /**
     * Registers the service's methods on the adapter's one server, after the interface is served.
     *
     * @param server The adapter's server.
     * @param description The adapter's checked describe; a call to a function it does not name is
     *     answered with {@link BuildServer#notSupported(ServiceContract, String)}.
     */
    void register(VarlinkServer server, AdapterDescription description);
}
