package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLSession;
import org.junit.jupiter.api.Test;

class ProxyResponseTest {

    private HttpResponse<InputStream> response(int status, String type, String body) {
        return new HttpResponse<>() {
            @Override
            public int statusCode() {
                return status;
            }

            @Override
            public HttpRequest request() {
                return HttpRequest.newBuilder(URI.create("https://api.example")).build();
            }

            @Override
            public Optional<HttpResponse<InputStream>> previousResponse() {
                return Optional.empty();
            }

            @Override
            public HttpHeaders headers() {
                return HttpHeaders.of(
                        type.isEmpty() ? Map.of() : Map.of("content-type", List.of(type)),
                        (a, b) -> true);
            }

            @Override
            public InputStream body() {
                return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
            }

            @Override
            public Optional<SSLSession> sslSession() {
                return Optional.empty();
            }

            @Override
            public URI uri() {
                return URI.create("https://api.example");
            }

            @Override
            public HttpClient.Version version() {
                return HttpClient.Version.HTTP_1_1;
            }
        };
    }

    @Test
    void withholdsACredentialWithoutRepeatingItToTheLogOrAnswer() throws Exception {
        final List<String> log = new ArrayList<>();
        final var out = new ByteArrayOutputStream();

        new ProxyResponse(log::add)
                .writeResponse(
                        out,
                        response(200, "application/json", "{\"access_token\":\"fake-token\"}"),
                        null);

        assertThat(out.toString(StandardCharsets.UTF_8))
                .startsWith("HTTP/1.1 400")
                .doesNotContain("fake-token");
        assertThat(log).containsExactly("answer withheld: it carried a credential");
    }

    @Test
    void aTemporaryUpstreamFailureStaysRetryableWhenWithheld() throws Exception {
        for (final int status : List.of(429, 500, 503)) {
            final var out = new ByteArrayOutputStream();
            new ProxyResponse(line -> {})
                    .writeResponse(out, response(status, "text/html", "unreadable"), null);
            assertThat(out.toString(StandardCharsets.UTF_8)).startsWith("HTTP/1.1 502");
        }
    }

    @Test
    void passesJsonAndUntypedEventsButRefusesUnreadableMaterial() throws Exception {
        for (final String type : List.of("application/json", "")) {
            final var out = new ByteArrayOutputStream();
            new ProxyResponse(line -> {})
                    .writeResponse(out, response(200, type, "{\"ok\":true}"), null);
            assertThat(out.toString(StandardCharsets.UTF_8))
                    .startsWith("HTTP/1.1 200")
                    .contains("{\"ok\":true}")
                    .endsWith("0\r\n\r\n");
        }
        final var events = new ByteArrayOutputStream();
        new ProxyResponse(line -> {})
                .writeResponse(events, response(200, "", "data: {\"ok\":true}\n\n"), null);
        assertThat(events.toString(StandardCharsets.UTF_8))
                .startsWith("HTTP/1.1 200")
                .contains("data:");
        final var unreadable = new ByteArrayOutputStream();
        new ProxyResponse(line -> {})
                .writeResponse(unreadable, response(200, "", "[tokens]"), null);
        assertThat(unreadable.toString(StandardCharsets.UTF_8)).startsWith("HTTP/1.1 400");
    }

    @Test
    void cutsOffACredentialBeyondThePeekBeforeItsValueCrosses() {
        final List<String> log = new ArrayList<>();
        final var out = new ByteArrayOutputStream();
        final String body =
                "{\"padding\":\""
                        + "x".repeat(VaultProxy.PEEK * 2)
                        + "\",\"access_token\":\"fake-late\"}";

        assertThatThrownBy(
                        () ->
                                new ProxyResponse(log::add)
                                        .writeResponse(
                                                out, response(200, "application/json", body), null))
                .isInstanceOf(IOException.class);
        assertThat(out.toString(StandardCharsets.UTF_8))
                .startsWith("HTTP/1.1 200")
                .doesNotContain("fake-late");
        assertThat(log)
                .containsExactly("answer cut off: it carried a credential after the first bytes");
    }

    @Test
    void theUsageReaderSeesThePassedAnswerAndItsOriginalStatus() throws Exception {
        final var work = new AtomicReference<Runnable>();
        final var recorded = new AtomicReference<Map<String, Object>>();
        final var seen = new AtomicReference<List<String>>();
        final var status = new AtomicReference<Integer>();
        final String body = "{\"ok\":true}";
        final var observation =
                new UsageObservation(
                        new UsageReading(
                                "example",
                                "/v1/example",
                                new byte[0],
                                false,
                                (target, request, stream, blocks, code, headers) -> {
                                    seen.set(blocks);
                                    status.set(code);
                                    return null;
                                },
                                List.of(),
                                line -> {}),
                        recorded::set,
                        work::set);
        final var out = new ByteArrayOutputStream();

        new ProxyResponse(line -> {})
                .writeResponse(out, response(201, "application/json", body), observation);
        work.get().run();

        assertThat(seen.get()).containsExactly(body);
        assertThat(status.get()).isEqualTo(201);
        assertThat(recorded.get()).containsEntry("end", "complete").containsEntry("status", 201);
        assertThat(out.toString(StandardCharsets.UTF_8)).startsWith("HTTP/1.1 201").contains(body);
    }
}
