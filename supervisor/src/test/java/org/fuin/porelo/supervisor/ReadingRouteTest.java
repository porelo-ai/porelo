package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A credential lent for reading. Harm: a task comments, pushes or merges in the person's name with
 * a sign-in it was lent to read with.
 */
class ReadingRouteTest {

    private static final String LENT_TOKEN = "porelo_lent_phantom";

    private static final String ORDINARY_TOKEN = "porelo_ordinary_phantom";

    private static final String REAL = "real-sign-in-token";

    private HttpServer forge;

    private final List<String> atForge = new CopyOnWriteArrayList<>();

    private final List<String> log = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() throws IOException {
        forge = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        forge.createContext(
                "/",
                exchange -> {
                    atForge.add(
                            exchange.getRequestMethod()
                                    + " "
                                    + exchange.getRequestURI()
                                    + " "
                                    + exchange.getRequestHeaders().getFirst("Authorization"));
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    if ("HEAD".equals(exchange.getRequestMethod())) {
                        exchange.sendResponseHeaders(200, -1);
                    } else {
                        final byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, body.length);
                        exchange.getResponseBody().write(body);
                    }
                    exchange.close();
                });
        forge.start();
    }

    @AfterEach
    void stop() {
        forge.stop(0);
    }

    private String send(final String token, final String line, final String... headers)
            throws IOException {
        final String upstream = "http://127.0.0.1:" + forge.getAddress().getPort();
        final TokenExchange exchange =
                presented ->
                        switch (presented) {
                            case LENT_TOKEN -> new TokenExchange.Granted(REAL, "lent");
                            case ORDINARY_TOKEN -> new TokenExchange.Granted("key", "ordinary");
                            default -> new TokenExchange.Rejected();
                        };
        try (VaultProxy proxy =
                new VaultProxy(
                        Destination.here(),
                        upstream,
                        exchange,
                        "Authorization",
                        "Bearer ",
                        null,
                        Map.of(
                                "lent",
                                VaultProxy.Route.reading(upstream, "Authorization", "Bearer "),
                                "ordinary",
                                new VaultProxy.Route(upstream, "Authorization", "Bearer ", null)),
                        log::add)) {
            Thread.ofPlatform().daemon().start(proxy);
            final StringBuilder request =
                    new StringBuilder(line)
                            .append(" HTTP/1.1\r\nAuthorization: Bearer ")
                            .append(token)
                            .append("\r\nContent-Length: 0\r\n");
            for (final String header : headers) {
                request.append(header).append("\r\n");
            }
            request.append("\r\n");
            try (SocketChannel channel = Destination.connected(proxy.port())) {
                channel.write(ByteBuffer.wrap(request.toString().getBytes(StandardCharsets.UTF_8)));
                return new String(
                        Channels.newInputStream(channel).readAllBytes(), StandardCharsets.UTF_8);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "HEAD"})
    void aReadingRequestReachesTheForgeWithTheRealToken(final String method) throws IOException {
        assertThat(send(LENT_TOKEN, method + " /items/7")).startsWith("HTTP/1.1 200");

        assertThat(atForge).containsExactly(method + " /items/7 Bearer " + REAL);
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "PUT", "PATCH", "DELETE", "OPTIONS", "get", "MERGE"})
    void everyOtherMethodIsRefusedAndNeverReachesTheForge(final String method) throws IOException {
        final String answer = send(LENT_TOKEN, method + " /items/7/comments");

        assertThat(atForge).as("what the forge counted").isEmpty();
        assertThat(answer).startsWith("HTTP/1.1 403").contains("only GET and HEAD");
        assertThat(log).singleElement().asString().contains("-> 403").doesNotContain(REAL);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "X-HTTP-Method-Override: POST",
                "x-http-method: DELETE",
                "X-METHOD-OVERRIDE: patch"
            })
    void aHeaderThatOverridesTheMethodIsRefusedAndNeverReachesTheForge(final String header)
            throws IOException {
        final String answer = send(LENT_TOKEN, "GET /items/7", header);

        assertThat(atForge).as("what the forge counted").isEmpty();
        assertThat(answer).startsWith("HTTP/1.1 403").contains("overrides its method");
    }

    @Test
    void anOrdinaryCredentialBesideItStillWrites() throws IOException {
        assertThat(send(ORDINARY_TOKEN, "POST /items/7/comments", "X-HTTP-Method-Override: PUT"))
                .startsWith("HTTP/1.1 200");

        assertThat(atForge).containsExactly("POST /items/7/comments Bearer key");
    }
}
