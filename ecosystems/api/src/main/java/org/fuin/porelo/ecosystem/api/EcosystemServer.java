package org.fuin.porelo.ecosystem.api;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.fuin.porelo.contracts.adapter.ecosystem.EcosystemRoutes;
import org.fuin.porelo.contracts.adapter.ecosystem.NotSupported;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.contracts.http.HttpServer;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.DescribedCalls;

/**
 * The plugin's side of {@link EcosystemProtocol}: binds the socket and answers Porelo with an
 * {@link Ecosystem}. Every call is answered to the socket's owner alone, and one whose function the
 * describe does not name is answered {@code NotSupported} without calling the plugin.
 */
public class EcosystemServer implements AutoCloseable {

    private final HttpServer server;

    /**
     * Checks the describe against Porelo's contract, binds the socket and serves both.
     *
     * @param ecosystem The plugin to serve.
     * @param socket Where to create the socket.
     * @throws AdapterRefused When the plugin's own describe is not one Porelo would accept.
     * @throws UncheckedIOException When the socket cannot be created.
     */
    public EcosystemServer(final Ecosystem ecosystem, final Path socket) {
        this(ecosystem, socket, UnaryOperator.identity());
    }

    /**
     * Checks the describe, binds the socket and serves both, with something around each call.
     *
     * @param ecosystem The plugin to serve.
     * @param socket Where to create the socket.
     * @param around Gives the routes with what stands around each call, such as a span.
     * @throws AdapterRefused When the plugin's own describe is not one Porelo would accept.
     * @throws UncheckedIOException When the socket cannot be created.
     */
    public EcosystemServer(
            final Ecosystem ecosystem,
            final Path socket,
            final UnaryOperator<ContractRoutes> around) {
        final HttpServer.Settings settings = settings(ecosystem, socket, around);
        try {
            this.server = HttpServer.bind(settings);
        } catch (IOException ex) {
            throw new UncheckedIOException(
                    "Cannot serve on " + socket + ": " + ex.getMessage(), ex);
        }
    }

    /**
     * Returns what is served: the describe and the build-tool service.
     *
     * @param ecosystem The plugin.
     * @param socket Where to create the socket.
     * @param around Gives the routes with what stands around each call.
     * @return The server's settings, each call held to the functions the describe names.
     */
    static HttpServer.Settings settings(
            final Ecosystem ecosystem,
            final Path socket,
            final UnaryOperator<ContractRoutes> around) {
        final AdapterDescription description =
                ecosystem.describe().checked(EcosystemContracts.KNOWN);
        return AdapterHttp.serving(
                socket,
                description,
                List.of(
                        around.apply(
                                EcosystemRoutes.of(
                                        new EcosystemAnswers(ecosystem),
                                        operation -> Allowed.OWNER,
                                        DescribedCalls.guard(
                                                EcosystemContracts.BUILD_TOOL,
                                                description,
                                                NotSupported::new)))));
    }

    /**
     * Returns the socket path.
     *
     * @return Path Porelo connects to.
     */
    public Path socketPath() {
        return server.socket();
    }

    /** Serves until the process is stopped. */
    public void serve() {
        server.run();
    }

    @Override
    public void close() {
        server.close();
    }

    /**
     * Returns what {@code Describe} answers, which {@code describe} on the command line prints too.
     *
     * @param ecosystem The plugin.
     * @return The adapter's common describe answer.
     */
    static Map<String, Object> description(final Ecosystem ecosystem) {
        return ecosystem.describe().checked(EcosystemContracts.KNOWN).asMap();
    }
}
