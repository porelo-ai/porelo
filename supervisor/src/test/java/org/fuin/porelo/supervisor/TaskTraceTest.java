package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.vault.PhantomToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A task chooses what its {@code traceparent} and {@code tracestate} hold. Harm: passed on, they
 * carry a task's text out of its own request, to a destination that logs them, and put its work
 * into a trace of the task's choosing.
 */
class TaskTraceTest {

    /** The task's token, the first part of its repositories' addresses. */
    private static final PhantomToken OWN =
            PhantomToken.mint("task", "repositories", java.time.Instant.MAX);

    private static final String PLANTED_TRACE =
            "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01";

    private static final String PLANTED_STATE = "planted=marker-value";

    private static final String HEADERS =
            "Traceparent: "
                    + PLANTED_TRACE
                    + "\r\nTRACESTATE: "
                    + PLANTED_STATE
                    + "\r\nBaggage: planted=marker-value\r\nBAGGAGE: more=marker-value\r\n";

    @Test
    void aTasksTraceReachesNoModelProvider(@TempDir Path dir) throws IOException {
        try (Destination provider = Destination.tcp(Destination.json("{}"));
                VaultProxy proxy = vault(dir, provider.address(), Map.of())) {
            Destination.send(proxy.port(), request("model-token"));

            carriesNoTrace(provider);
        }
    }

    @Test
    void aTasksTraceReachesNoForge(@TempDir Path dir) throws IOException {
        try (Destination forge = Destination.tcp(Destination.json("{}"));
                VaultProxy proxy =
                        vault(
                                dir,
                                "https://provider.invalid",
                                Map.of("forge", route(forge.address())))) {
            Destination.send(proxy.port(), request("forge-token"));

            carriesNoTrace(forge);
        }
    }

    @Test
    void aTasksTraceReachesNoMcpServerOnThisHost(@TempDir Path dir) throws IOException {
        try (Destination mcp = Destination.unix(dir, Destination.json("{}"));
                VaultProxy proxy =
                        vault(
                                dir,
                                "https://provider.invalid",
                                Map.of("mcp", route(mcp.address())))) {
            Destination.send(proxy.port(), request("mcp-token"));

            carriesNoTrace(mcp);
        }
    }

    @Test
    void aTasksTraceReachesNoPackageRepository(@TempDir Path dir) throws IOException {
        try (Destination repository = Destination.tcp(Destination.json("{}"));
                RepositoryProxy proxy = repositories(dir, repository.address())) {
            Destination.send(
                    proxy.port(),
                    "GET /" + OWN.value() + "/corp/demo.json HTTP/1.1\r\n" + HEADERS + "\r\n");

            carriesNoTrace(repository);
        }
    }

    private static void carriesNoTrace(Destination destination) {
        assertThat(destination.heads())
                .as("the one request that reached the destination")
                .singleElement()
                .satisfies(
                        head -> {
                            assertThat(head.value("traceparent")).as("traceparent").isNull();
                            assertThat(head.value("tracestate")).as("tracestate").isNull();
                            assertThat(head.value("baggage")).as("baggage").isNull();
                        });
    }

    private static String request(String token) {
        return "POST /v1/anything HTTP/1.1\r\nX-Api-Key: "
                + token
                + "\r\n"
                + HEADERS
                + "Content-Length: 2\r\n\r\n{}";
    }

    private static VaultProxy.Route route(String upstream) {
        return new VaultProxy.Route(upstream, "Authorization", "Bearer ", null);
    }

    /** A broker whose tokens are {@code <route>-token}, the agent's own {@code model-token}. */
    private static VaultProxy vault(
            Path dir, String upstream, Map<String, VaultProxy.Route> routes) {
        final VaultProxy proxy =
                new VaultProxy(
                        Destination.here(),
                        upstream,
                        presented ->
                                new TokenExchange.Granted(
                                        "the-real-key", presented.replace("-token", "")),
                        "x-api-key",
                        "",
                        null,
                        routes,
                        line -> {});
        Thread.ofPlatform().daemon().start(proxy);
        return proxy;
    }

    private static RepositoryProxy repositories(Path dir, String base) {
        final RepositoryProxy proxy =
                new RepositoryProxy(
                        OWN,
                        Destination.here(),
                        List.of(
                                new RepositoryProxy.Repository(
                                        "corp",
                                        base + "/repository/",
                                        "Authorization",
                                        "Basic the-real-key",
                                        List.of("the-real-key"))),
                        line -> {},
                        Path.of("/nonexistent/porelo-no-authorities"));
        Thread.ofPlatform().daemon().start(proxy);
        return proxy;
    }
}
