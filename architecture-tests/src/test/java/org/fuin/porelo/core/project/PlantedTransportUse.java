package org.fuin.porelo.core.project;

import org.fuin.porelo.wire.varlink.VarlinkServer;

/** A project record that names the varlink transport: CoreLayersTest must refuse it. */
public final class PlantedTransportUse {

    private PlantedTransportUse() {}

    /**
     * Names the transport's server.
     *
     * @return The server's class.
     */
    public static Class<?> server() {
        return VarlinkServer.class;
    }
}
