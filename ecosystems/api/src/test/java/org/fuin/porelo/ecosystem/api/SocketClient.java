package org.fuin.porelo.ecosystem.api;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.wire.adapter.AdapterHttp;

/**
 * Asks an adapter's socket with documents written by hand, so a test can send what no generated
 * request holds: a member left out, a member of the wrong kind.
 */
final class SocketClient implements AutoCloseable {

    private static final Duration LIMIT = Duration.ofSeconds(30);

    private final HttpClient http;

    SocketClient(final Path socket) {
        http = AdapterHttp.client(socket, LIMIT);
    }

    /**
     * Sends one call.
     *
     * @param path The call's path, such as {@code /Ecosystem/Detect}.
     * @param request The request's document.
     * @return The answer's document.
     * @throws ContractException The error it was answered with, by its name on the wire.
     */
    Map<String, Object> call(final String path, final Map<String, ?> request) {
        final HttpClient.PlainAnswer answer;
        try {
            answer =
                    http.plain(
                            new HttpClient.PlainRequest(
                                    "POST",
                                    path,
                                    List.of(
                                            new HttpClient.Header(
                                                    "Content-Type", "application/json")),
                                    Json.write(request).getBytes(StandardCharsets.UTF_8)),
                            AdapterHttp.within(LIMIT));
        } catch (CallFailedException ex) {
            throw new AssertionError(path + " was not answered: " + ex.getMessage(), ex);
        }
        final Map<String, Object> document =
                members(Json.parseExact(new String(answer.body(), StandardCharsets.UTF_8)));
        if (answer.status() >= 400) {
            throw new ContractException(
                    String.valueOf(document.get("error")),
                    answer.status(),
                    members(document.getOrDefault("parameters", Map.of())));
        }
        return document;
    }

    private static Map<String, Object> members(final Object document) {
        final Map<String, Object> members = new LinkedHashMap<>();
        ((Map<?, ?>) document).forEach((name, value) -> members.put((String) name, value));
        return members;
    }

    @Override
    public void close() {
        http.close();
    }
}
