package org.fuin.porelo.core.project;

import org.fuin.porelo.contracts.http.HttpServer;

/** A project record that names the HTTP transport: CoreLayersTest must refuse it. */
public final class PlantedTransportUse {

    private PlantedTransportUse() {}

    /**
     * Names the transport's server.
     *
     * @return The server's class.
     */
    public static Class<?> server() {
        return HttpServer.class;
    }
}
