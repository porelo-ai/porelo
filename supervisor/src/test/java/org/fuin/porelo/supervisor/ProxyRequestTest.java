package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;

class ProxyRequestTest {

    private ProxyRequest request(String query, List<String> log) {
        return new ProxyRequest(
                "https://api.example",
                presented -> new TokenExchange.Granted("fake-real"),
                "x-route-key",
                "Bearer ",
                query,
                Map.of(
                        "other",
                        new VaultProxy.Route(
                                "https://other.example", "x-other-key", "", "other_key")),
                Map.of("x-organization", "chosen"),
                null,
                Duration.ofMinutes(10),
                log::add,
                null,
                Map.of(),
                McpSpans.NONE);
    }

    private ProxyRequest.Prepared prepared(String query) throws Exception {
        final String wire =
                "POST /v1/example?key=fake-phantom&other_key=fake-other&keep=yes HTTP/1.1\r\n"
                        + "Host: api.example\r\nAuthorization: Bearer fake-phantom\r\n"
                        + "x-route-key: fake-route\r\nx-other-key: fake-other\r\n"
                        + "x-organization: container-choice\r\nAccept-Encoding: gzip\r\n"
                        + "Content-Length: 2\r\nContent-Type: application/json\r\n\r\n{}";
        final var in = new ByteArrayInputStream(wire.getBytes(StandardCharsets.UTF_8));
        final var head = Objects.requireNonNull(HttpHead.read(in));
        return Objects.requireNonNull(
                request(query, new ArrayList<>()).prepare(head, in, new ByteArrayOutputStream()));
    }

    @Test
    void replacesEveryCredentialHeaderAfterReadingTheBody() throws Exception {
        final var prepared = prepared(null);
        final var outbound = prepared.outbound();

        assertThat(outbound.headers().firstValue("x-route-key")).contains("Bearer fake-real");
        assertThat(outbound.headers().firstValue("authorization")).isEmpty();
        assertThat(outbound.headers().firstValue("x-other-key")).isEmpty();
        assertThat(outbound.headers().firstValue("x-organization")).contains("chosen");
        assertThat(outbound.headers().firstValue("accept-encoding")).contains("identity");
        assertThat(outbound.timeout()).contains(Duration.ofMinutes(10));
        assertThat(prepared.request().body()).isEqualTo("{}".getBytes(StandardCharsets.UTF_8));
        assertThat(prepared.toString()).doesNotContain("fake-real", "fake-phantom", "fake-other");
    }

    @Test
    void putsTheKeyOnlyInTheChosenQueryParameter() throws Exception {
        final var outbound = prepared("key").outbound();

        assertThat(outbound.uri().toString())
                .isEqualTo("https://api.example/v1/example?keep=yes&key=fake-real");
        assertThat(outbound.headers().firstValue("x-route-key")).isEmpty();
        assertThat(outbound.headers().firstValue("authorization")).isEmpty();
        assertThat(outbound.headers().firstValue("x-other-key")).isEmpty();
    }

    @Test
    void refusesAGrantBeforeAnyRequestCanBeSentAndLogsNoToken() throws Exception {
        final String body = "grant_type=refresh_token&refresh_token=fake-phantom";
        final String wire =
                "POST /token?key=fake-phantom HTTP/1.1\r\nContent-Length: "
                        + body.length()
                        + "\r\n\r\n"
                        + body;
        final var in = new ByteArrayInputStream(wire.getBytes(StandardCharsets.UTF_8));
        final var head = Objects.requireNonNull(HttpHead.read(in));
        final var out = new ByteArrayOutputStream();
        final List<String> log = new ArrayList<>();

        assertThat(request("key", log).prepare(head, in, out)).isNull();
        assertThat(out.toString(StandardCharsets.UTF_8)).startsWith("HTTP/1.1 403");
        assertThat(String.join("\n", log))
                .contains("token grant refused")
                .doesNotContain("fake-real", "fake-phantom");
    }

    @Test
    void refusesRepeatedFramingBeforeExchangingTheToken() throws Exception {
        final var in =
                new ByteArrayInputStream(
                        ("POST / HTTP/1.1\r\nContent-Length: 0\r\nContent-Length: 1\r\n\r\n")
                                .getBytes(StandardCharsets.UTF_8));
        final var head = Objects.requireNonNull(HttpHead.read(in));
        final var request =
                new ProxyRequest(
                        "https://api.example",
                        presented -> {
                            throw new AssertionError(
                                    "a repeated framing must be refused before token exchange");
                        },
                        "authorization",
                        "Bearer ",
                        null,
                        Map.of(),
                        Map.of(),
                        null,
                        Duration.ofMinutes(10),
                        line -> {},
                        null,
                        Map.of(),
                        McpSpans.NONE);
        final var out = new ByteArrayOutputStream();

        assertThat(request.prepare(head, in, out)).isNull();
        assertThat(out.toString(StandardCharsets.UTF_8)).startsWith("HTTP/1.1 400");
        assertThat(ProxyRequest.strippedHeaders())
                .containsExactlyInAnyOrder(
                        "authorization", "x-api-key", "private-token", "proxy-authorization");
        assertThat(ProxyRequest.forwardable(":status")).isFalse();
        assertThat(ProxyRequest.forwardable("Transfer-Encoding")).isFalse();
        assertThat(ProxyRequest.forwardable("request-id")).isTrue();
    }
}
