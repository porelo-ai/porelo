package org.fuin.porelo.testing;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A collector on this machine that keeps the bytes it was sent: what telemetry in memory leaves out
 * of its records may still leave the process.
 */
public final class TestCollector implements AutoCloseable {

    private final List<String> bodies = new CopyOnWriteArrayList<>();

    private final HttpServer server;

    /**
     * Starts listening on a free port.
     *
     * @throws IOException If it cannot.
     */
    public TestCollector() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/",
                exchange -> {
                    try (exchange) {
                        // One byte for each character, so a text is found among binary fields.
                        bodies.add(
                                new String(
                                        exchange.getRequestBody().readAllBytes(),
                                        StandardCharsets.ISO_8859_1));
                        exchange.getResponseHeaders().set("Content-Type", "application/x-protobuf");
                        exchange.sendResponseHeaders(200, -1);
                    }
                });
        server.start();
    }

    /**
     * Returns the settings that send a program's telemetry here.
     *
     * @return Environment variables.
     */
    public Map<String, String> settings() {
        return Map.of(
                "OTEL_EXPORTER_OTLP_ENDPOINT", "http://127.0.0.1:" + server.getAddress().getPort());
    }

    /**
     * Returns everything sent so far.
     *
     * @return The bodies one after the other.
     */
    public String received() {
        return String.join("\n", bodies);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
