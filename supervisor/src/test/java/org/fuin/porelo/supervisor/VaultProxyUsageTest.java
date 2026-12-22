package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.agent.api.UsageDeclaration;
import org.fuin.porelo.agent.api.UsageRewrite;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Prevents lost billing counts, private records and changed provider answers. */
class VaultProxyUsageTest {
    private static final String REAL = "real-private-credential";
    private static final String PHANTOM = "phantom-private-token";

    private record Replay(byte[] answer, byte[] request, Map<?, ?> record, String log) {}

    private Replay replay(
            Path dir,
            String path,
            String request,
            byte[] answer,
            boolean stream,
            UsageDeclaration declaration,
            UsageReader reader,
            int status)
            throws Exception {
        final var received = new AtomicReference<byte[]>();
        final List<String> logs = new CopyOnWriteArrayList<>();
        final Path record = dir.resolve("usage.jsonl");
        final Path socket = dir.resolve("broker/vault.sock");
        final HttpServer provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext(
                "/",
                exchange -> {
                    final byte[] arrived = exchange.getRequestBody().readAllBytes();
                    received.set(arrived);
                    final byte[] payload = answer;
                    exchange.getResponseHeaders()
                            .set("Content-Type", stream ? "text/event-stream" : "application/json");
                    exchange.getResponseHeaders().set("X-Private", "HEADER_PRIVATE");
                    exchange.sendResponseHeaders(status, payload.length);
                    try (var out = exchange.getResponseBody()) {
                        out.write(payload);
                    }
                });
        provider.start();
        try {
            final byte[] decoded;
            try (VaultProxy proxy =
                    new VaultProxy(
                            socket,
                            "http://127.0.0.1:" + provider.getAddress().getPort(),
                            token ->
                                    PHANTOM.equals(token)
                                            ? new TokenExchange.Granted(REAL)
                                            : new TokenExchange.Rejected(),
                            "Authorization",
                            "Bearer ",
                            null,
                            Map.of(),
                            Map.of(),
                            logs::add,
                            dir.resolve("no-authorities"),
                            new VaultProxy.Usage(
                                    record,
                                    "test-worker",
                                    "test-provider",
                                    "test-key",
                                    declaration,
                                    reader,
                                    dir.resolve("usage-limits")))) {
                Thread.ofVirtual().start(proxy);
                final byte[] body = request.getBytes(StandardCharsets.UTF_8);
                final byte[] reply;
                try (SocketChannel client =
                        SocketChannel.open(UnixDomainSocketAddress.of(socket))) {
                    final var out = Channels.newOutputStream(client);
                    out.write(
                            ("POST "
                                            + path
                                            + " HTTP/1.1\r\nAuthorization: Bearer "
                                            + PHANTOM
                                            + "\r\nX-Private: HEADER_PRIVATE\r\nContent-Length: "
                                            + body.length
                                            + "\r\nContent-Type: application/json\r\n\r\n")
                                    .getBytes(StandardCharsets.UTF_8));
                    out.write(body);
                    out.flush();
                    reply = Channels.newInputStream(client).readAllBytes();
                }
                final String raw = new String(reply, StandardCharsets.UTF_8);
                final int start = raw.indexOf("\r\n\r\n") + 4;
                final byte[] after = java.util.Arrays.copyOfRange(reply, start, reply.length);
                decoded =
                        raw.substring(0, start).contains("Transfer-Encoding: chunked")
                                ? HttpHead.readChunked(
                                        new ByteArrayInputStream(after), answer.length + 1)
                                : after;
            }
            if (UsageRequest.matches(declaration, path)) {
                assertThat(Files.exists(record))
                        .as("broker shutdown drains every completed generation record")
                        .isTrue();
                final String line = Files.readString(record);
                assertThat(line.lines().count()).as("one request writes one record").isEqualTo(1);
                assertThat(line + String.join("\n", logs))
                        .as("private text and credentials never enter records or logs")
                        .doesNotContain(
                                "PROMPT_PRIVATE",
                                "ANSWER_PRIVATE",
                                "TOOL_PRIVATE",
                                "HEADER_PRIVATE",
                                REAL,
                                PHANTOM);
                return new Replay(
                        decoded,
                        received.get(),
                        (Map<?, ?>) Json.parse(line),
                        String.join("\n", logs));
            }
            assertThat(Files.exists(record))
                    .as("non-generation paths create no usage record")
                    .isFalse();
            return new Replay(decoded, received.get(), Map.of(), String.join("\n", logs));
        } finally {
            provider.stop(0);
        }
    }

    private static final UsageDeclaration DECLARED =
            new UsageDeclaration(
                    List.of("/v1/example", ":generate"),
                    List.of(
                            new UsageRewrite(
                                    "/v1/example",
                                    true,
                                    Map.of("options.include_usage", Boolean.TRUE))),
                    List.of());

    private static final String SSE =
            "event: a\ndata: usage- model=answered-model input=70 cache=30 tool=lookup\n\n"
                    + "event: b\ndata: usage-end output=20 stop=done cost=0.0123\n\n";

    private static final String BODY =
            "{\"text\":\"usage-end model=answered-model input=70 cache=30 output=20 tool=lookup"
                    + " stop=done cost=0.0123\"}";

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void recordsTheAdaptersCountsWithoutChangingAnAnswer(boolean stream, @TempDir Path dir)
            throws Exception {
        final byte[] answer = (stream ? SSE : BODY).getBytes(StandardCharsets.UTF_8);
        final NeutralReader reader = new NeutralReader();

        final Replay seen =
                replay(
                        dir,
                        "/v1/example",
                        "{\"model\":\"asked-model\",\"stream\":"
                                + stream
                                + ",\"messages\":[{\"content\":\"PROMPT_PRIVATE\"}]}",
                        answer,
                        stream,
                        DECLARED,
                        reader,
                        200);

        assertThat(seen.answer())
                .as("the provider's answer reaches the agent byte for byte")
                .isEqualTo(answer);
        final Map<?, ?> line = seen.record();
        assertThat(line.keySet())
                .as("records contain only the documented metadata fields")
                .isEqualTo(
                        java.util.Set.of(
                                "time",
                                "agent",
                                "provider",
                                "credential",
                                "format",
                                "model_asked",
                                "model_answered",
                                "input",
                                "cache_read",
                                "cache_write",
                                "output",
                                "reasoning",
                                "reported",
                                "asked",
                                "tools",
                                "reported_cost",
                                "finish_reason",
                                "end",
                                "closed_by",
                                "status"));
        assertThat(line.get("format")).as("the adapter's name of it").isEqualTo("neutral");
        assertThat(line.get("status")).isEqualTo(200.0);
        assertThat(line.get("closed_by")).as("a complete response was not cut off").isNull();
        assertThat(line.get("reported_cost")).isEqualTo(Map.of("cost", "0.0123"));
        assertThat(line.get("input")).isEqualTo(70.0);
        assertThat(line.get("cache_read")).isEqualTo(30.0);
        assertThat(line.get("cache_write")).as("an unreported count stays null").isNull();
        assertThat(line.get("model_asked")).isEqualTo("asked-model");
        assertThat(line.get("model_answered")).isEqualTo("answered-model");
        assertThat(line.get("agent")).isEqualTo("test-worker");
        assertThat(line.get("provider")).isEqualTo("test-provider");
        assertThat(line.get("credential")).isEqualTo("test-key");
        assertThat(line.get("tools")).isEqualTo(Map.of("lookup", 1.0));
        assertThat(line.get("end")).as("the adapter saw the end mark").isEqualTo("complete");
        assertThat(line.get("asked"))
                .as("only a streamed request the declaration rewrites is changed")
                .isEqualTo(stream);
        assertThat(reader.calls).hasSize(1);
        assertThat(reader.calls.getFirst().stream()).isEqualTo(stream);
        assertThat(
                        new String(seen.request(), StandardCharsets.UTF_8)
                                .contains("\"include_usage\":true"))
                .as("the agent cannot turn usage off")
                .isEqualTo(stream);
        assertThat(reader.calls.getFirst().request())
                .as("the adapter is shown the request as sent upstream")
                .isEqualTo(new String(seen.request(), StandardCharsets.UTF_8));
    }

    @Test
    void keepsPartialCountsWhenTheProviderCutsAStreamOff(@TempDir Path dir) throws Exception {
        final byte[] answer =
                "event: a\ndata: usage- input=70\n\n".getBytes(StandardCharsets.UTF_8);

        final Replay seen =
                replay(
                        dir,
                        "/v1/example",
                        "{\"stream\":true}",
                        answer,
                        true,
                        DECLARED,
                        new NeutralReader(),
                        200);

        assertThat(seen.answer()).isEqualTo(answer);
        assertThat(seen.record().get("end")).as("no end mark arrived").isEqualTo("aborted");
        assertThat(seen.record().get("closed_by")).isEqualTo("provider");
        assertThat(seen.record().get("input")).isEqualTo(70.0);
        assertThat(seen.record().get("output")).as("unknown output is never zero").isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/v1/example/count_tokens", "/models/model:countTokens", "/models"})
    void doesNotRecordAPathTheAgentDidNotDeclare(String path, @TempDir Path dir) throws Exception {
        final byte[] answer = "{\"input_tokens\":70}".getBytes(StandardCharsets.UTF_8);
        final NeutralReader reader = new NeutralReader();

        assertThat(replay(dir, path, "{}", answer, false, DECLARED, reader, 200).answer())
                .as("such calls still relay their answer")
                .isEqualTo(answer);
        assertThat(reader.calls).as("and nothing is asked of the adapter").isEmpty();
    }

    @Test
    void theAdapterIsShownTheTargetWithoutAnyQueryValue(@TempDir Path dir) throws Exception {
        final NeutralReader reader = new NeutralReader();

        replay(
                dir,
                "/v1/example?key=QUERY_SECRET&alt=sse",
                "{}",
                "usage- input=3".getBytes(StandardCharsets.UTF_8),
                false,
                DECLARED,
                reader,
                200);

        assertThat(reader.calls).hasSize(1);
        assertThat(reader.calls.getFirst().target())
                .doesNotContain("QUERY_SECRET")
                .startsWith("/v1/example?key=");
    }

    @Test
    void aPathOfNoKnownProviderIsObservedWhenTheAgentDeclaresIt(@TempDir Path dir)
            throws Exception {
        final UsageDeclaration neutral =
                new UsageDeclaration(List.of("/v9/anything"), List.of(), List.of());

        final Replay seen =
                replay(
                        dir,
                        "/v9/anything",
                        "{}",
                        BODY.getBytes(StandardCharsets.UTF_8),
                        false,
                        neutral,
                        new NeutralReader(),
                        200);

        assertThat(seen.record().get("input")).isEqualTo(70.0);
    }

    @Test
    void aDeclarationWithNoRewriteLeavesTheRequestAlone(@TempDir Path dir) throws Exception {
        final String request = "{ \"stream\": true, \"model\": \"asked-model\" }";
        final UsageDeclaration none =
                new UsageDeclaration(List.of("/v1/example"), List.of(), List.of());

        final Replay seen =
                replay(
                        dir,
                        "/v1/example",
                        request,
                        SSE.getBytes(StandardCharsets.UTF_8),
                        true,
                        none,
                        new NeutralReader(),
                        200);

        assertThat(seen.request()).isEqualTo(request.getBytes(StandardCharsets.UTF_8));
        assertThat(seen.record().get("asked")).isEqualTo(false);
    }

    @Test
    void anAgentWhoseAdapterCannotReadUsageHasEveryUsageUnknown(@TempDir Path dir)
            throws Exception {
        final Replay seen =
                replay(
                        dir,
                        "/v1/example",
                        "{}",
                        BODY.getBytes(StandardCharsets.UTF_8),
                        false,
                        DECLARED,
                        null,
                        200);

        assertThat(seen.record().get("input")).isNull();
        assertThat(seen.record().get("end")).as("the relay itself completed").isEqualTo("complete");
    }

    @Test
    void aNonJsonRequestPassesThroughUnchanged(@TempDir Path dir) throws Exception {
        final String request = "not JSON PROMPT_PRIVATE";

        final Replay seen =
                replay(
                        dir,
                        "/v1/example",
                        request,
                        BODY.getBytes(StandardCharsets.UTF_8),
                        false,
                        DECLARED,
                        new NeutralReader(),
                        200);

        assertThat(seen.request()).isEqualTo(request.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void anAdapterFailureKeepsAllTheAnswerBytesAndWarnsOnce(@TempDir Path dir) throws Exception {
        final byte[] answer = "{\"text\":\"ANSWER_PRIVATE\"}".getBytes(StandardCharsets.UTF_8);

        final Replay seen =
                replay(
                        dir,
                        "/v1/example",
                        "{}",
                        answer,
                        false,
                        DECLARED,
                        (target, request, stream, events, status, headers) -> {
                            throw new IllegalStateException("ANSWER_PRIVATE");
                        },
                        200);

        assertThat(seen.answer())
                .as("a failed reading cannot withhold or alter a byte")
                .isEqualTo(answer);
        assertThat(seen.record().get("input")).isNull();
        assertThat(seen.log().lines().filter(line -> line.contains("read-usage")).count())
                .isEqualTo(1);
    }

    @Test
    void anAnswerWithheldForItsCredentialIsNotRecordedAsComplete(@TempDir Path dir)
            throws Exception {
        // The agent got nothing: called complete, the record would say a request succeeded.
        final byte[] answer =
                "{\"access_token\":\"a\",\"refresh_token\":\"b\"}".getBytes(StandardCharsets.UTF_8);

        final Replay seen =
                replay(dir, "/v1/example", "{}", answer, false, DECLARED, new NeutralReader(), 200);

        assertThat(new String(seen.answer(), StandardCharsets.UTF_8))
                .doesNotContain("access_token");
        assertThat(seen.record().get("end")).isEqualTo("error");
    }

    @Test
    void onlyTheDeclaredHeadersAndTheStatusReachTheAdapterThroughTheProxy(@TempDir Path dir)
            throws Exception {
        final List<String> seen = new CopyOnWriteArrayList<>();
        final UsageReader recording =
                (target, request, stream, events, status, headers) -> {
                    seen.add(status + " " + new java.util.TreeMap<>(headers));
                    return null;
                };
        replay(
                dir.resolve("declared"),
                "/v1/example",
                "{}",
                BODY.getBytes(StandardCharsets.UTF_8),
                false,
                new UsageDeclaration(DECLARED.paths(), DECLARED.rewrite(), List.of("x-private")),
                recording,
                429);
        replay(
                dir.resolve("none"),
                "/v1/example",
                "{}",
                BODY.getBytes(StandardCharsets.UTF_8),
                false,
                DECLARED,
                recording,
                200);

        assertThat(seen)
                .as("the provider's status, and only a header the definition names")
                .containsExactly("429 {x-private=HEADER_PRIVATE}", "200 {}");
    }

    @Test
    void aLimitTheAdapterReadsIsRecordedForTheAccountAndAPositiveAnswerClearsIt(@TempDir Path dir)
            throws Exception {
        final org.fuin.porelo.agent.api.AnswerUsage limited =
                new org.fuin.porelo.agent.api.AnswerUsage(
                        "test-format",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        List.of(),
                        Map.of(),
                        Map.of(),
                        null,
                        true,
                        true,
                        Boolean.TRUE,
                        null);
        final org.fuin.porelo.agent.api.AnswerUsage fine =
                new org.fuin.porelo.agent.api.AnswerUsage(
                        "test-format",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        List.of(),
                        Map.of(),
                        Map.of(),
                        null,
                        true,
                        false,
                        null,
                        null);
        final org.fuin.porelo.core.UsageLimits limits =
                new org.fuin.porelo.core.UsageLimits(dir.resolve("usage-limits"));

        replay(
                dir,
                "/v1/example",
                "{}",
                BODY.getBytes(StandardCharsets.UTF_8),
                false,
                DECLARED,
                (t, r, s, e, c, h) -> limited,
                429);
        assertThat(limits.standing(java.time.Instant.now(), line -> {}).orElseThrow())
                .singleElement()
                .extracting(org.fuin.porelo.core.UsageLimits.Limit::agent)
                .isEqualTo("test-worker");
        // The second request's own usage line; the account's limits stay.
        java.nio.file.Files.delete(dir.resolve("usage.jsonl"));

        replay(
                dir,
                "/v1/example",
                "{}",
                BODY.getBytes(StandardCharsets.UTF_8),
                false,
                DECLARED,
                (t, r, s, e, c, h) -> fine,
                200);
        assertThat(limits.standing(java.time.Instant.now(), line -> {}).orElseThrow()).isEmpty();
    }
}
