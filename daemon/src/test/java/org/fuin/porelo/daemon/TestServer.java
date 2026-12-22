package org.fuin.porelo.daemon;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Consumer;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.contracts.http.HttpServer;

/** Serves the contracts a test adds, to the person, as the daemon's own socket does. */
final class TestServer implements Runnable, AutoCloseable {

    private final HttpServer server;

    private final DaemonContracts contracts;

    private TestServer(final HttpServer server, final DaemonContracts contracts) {
        this.server = server;
        this.contracts = contracts;
    }

    /** Creates the socket with what the test adds; {@link #run()} serves it. */
    static TestServer of(final Path socket, final Consumer<DaemonContracts> adding)
            throws IOException {
        final DaemonContracts contracts = new DaemonContracts(DaemonContracts.Rules.NONE);
        adding.accept(contracts);
        return new TestServer(
                HttpServer.bind(HttpServer.Settings.of(socket, contracts.routes())), contracts);
    }

    /** Whom a call answers; empty when no contract added has it. */
    Optional<Allowed> allowedOf(final String call) {
        return contracts.routes().stream()
                .flatMap(contract -> contract.route(call).stream())
                .map(ContractRoutes.Route::allowed)
                .findFirst();
    }

    Path socket() {
        return server.socket();
    }

    @Override
    public void run() {
        server.run();
    }

    @Override
    public void close() {
        server.close();
    }
}
