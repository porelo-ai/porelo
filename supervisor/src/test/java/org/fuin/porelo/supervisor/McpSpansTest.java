package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.fuin.porelo.core.project.ToolRelease;
import org.fuin.porelo.supervisor.VaultProxy.Route;
import org.fuin.porelo.telemetry.AttributeKeys;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.telemetry.TelemetryInMemory.FinishedSpan;
import org.fuin.porelo.telemetry.TelemetryInMemory.Kind;
import org.fuin.porelo.telemetry.TelemetryInMemory.Measured;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What a collector is given of a task's MCP calls. Harm guarded: a word of an agent or a server
 * reaches whoever reads the traces; a task hangs its work into another's trace; or a call that
 * failed or was refused is missing where somebody looks for it.
 */
class McpSpansTest {

    private static final String MEASURE = "mcp.client.operation.duration";

    private static final String TASKS = "00-11111111111111111111111111111111-2222222222222222-01";

    private static final String AGENTS = "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01";

    private static final String KEY = "the-real-key";

    @TempDir Path home;

    private final TelemetryInMemory telemetry =
            TelemetryInMemory.service(
                    "service", "1", Map.of(), new PrintStream(OutputStream.nullOutputStream()));

    private HttpServer server;

    private final List<String> traces = new CopyOnWriteArrayList<>();

    private final List<VaultProxy> proxies = new ArrayList<>();

    private volatile UnaryOperator<String> answers = request -> "{}";

    private volatile int status = 200;

    /** What {@link #endless} wrote so far. */
    private final AtomicLong written = new AtomicLong();

    /** What the server streams as events in place of a whole answer. */
    private volatile @Nullable Stream stream;

    @FunctionalInterface
    private interface Stream {
        void write(OutputStream out) throws IOException;
    }

    private McpJudge judge = McpJudge.PASS;

    /** Where the calls go in place of the server, for an answer it cannot give. */
    private @Nullable String elsewhere;

    /** The credential the exchange grants. */
    private @Nullable String credential = KEY;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::answer);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    @AfterEach
    void stop() {
        proxies.forEach(VaultProxy::close);
        server.stop(0);
        telemetry.close();
    }

    private void answer(final HttpExchange exchange) throws IOException {
        traces.add(String.valueOf(exchange.getRequestHeaders().getFirst("traceparent")));
        final byte[] said =
                answers.apply(
                                new String(
                                        exchange.getRequestBody().readAllBytes(),
                                        StandardCharsets.UTF_8))
                        .getBytes(StandardCharsets.UTF_8);
        final Stream events = stream;
        if (events != null) {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(status, 0);
            try (exchange;
                    OutputStream out = exchange.getResponseBody()) {
                events.write(out);
            }
            return;
        }
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, said.length == 0 ? -1 : said.length);
        try (exchange;
                OutputStream out = exchange.getResponseBody()) {
            out.write(said);
        }
    }

    @Test
    void aListAndACallGiveOneSpanEachWithTheRequestBelowIt() throws Exception {
        final Path socket = gateway();
        lists(socket, "read_a");
        answers = request -> result(2, "\"content\":[{\"text\":\"planted-result\"}]");

        post(socket, "search", call(2, "read_a"));

        assertThat(calls())
                .extracting(FinishedSpan::name)
                .containsExactly("tools/list", "tools/call read_a");
        assertThat(calls().get(0).attributes())
                .as("the list, and nothing beside this")
                .isEqualTo(
                        Map.of(
                                "mcp.method.name", "tools/list",
                                "porelo.target", "search",
                                "porelo.task", "task-1",
                                "http.response.status_code", 200L));
        assertThat(calls().get(1).attributes())
                .as("the call, and nothing beside this")
                .isEqualTo(
                        Map.of(
                                "mcp.method.name", "tools/call",
                                "gen_ai.tool.name", "read_a",
                                "porelo.target", "search",
                                "porelo.task", "task-1",
                                "http.response.status_code", 200L));
        assertThat(calls())
                .allSatisfy(
                        call -> {
                            assertThat(call.kind()).isEqualTo(Kind.CLIENT);
                            assertThat(call.failed()).as("failed").isFalse();
                            assertThat(call.parentId()).as("a trace of its own").isNull();
                            assertThat(below(call)).as("the request below it").hasSize(1);
                        });
        assertThat(calls().get(0).traceId()).isNotEqualTo(calls().get(1).traceId());
        assertThat(measures())
                .as("counted by the same, without the task")
                .extracting(Measured::attributes)
                .containsExactlyInAnyOrder(
                        Map.of(
                                "mcp.method.name", "tools/list",
                                "porelo.target", "search",
                                "http.response.status_code", 200L),
                        Map.of(
                                "mcp.method.name", "tools/call",
                                "gen_ai.tool.name", "read_a",
                                "porelo.target", "search",
                                "http.response.status_code", 200L));
        assertThat(measures()).extracting(Measured::count).containsOnly(1L);
        holdsNothingOf("planted");
    }

    @Test
    void aCallToAnotherRouteGivesNoMcpAttribute() throws Exception {
        post(gateway(), "other", call(1, "read_a"));

        assertThat(telemetry.spans())
                .as("the request alone")
                .singleElement()
                .satisfies(
                        request ->
                                assertThat(request.attributes().keySet())
                                        .doesNotContain("mcp.method.name", "gen_ai.tool.name"));
        assertThat(measures()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aPlantedMethodAndAPlantedToolAreUnknown(final boolean refused) throws Exception {
        if (refused) {
            judge = new McpGrantJudge(granted("read_a"), () -> granted("read_a"));
        }
        final Path socket = gateway();
        lists(socket, "read_a");
        answers = request -> result(2, "");

        post(socket, "search", call(2, "planted-tool"));
        post(socket, "search", request(2, "planted/method", "\"name\":\"planted-name\""));

        final List<FinishedSpan> calls = calls().subList(1, 3);
        assertThat(calls)
                .extracting(FinishedSpan::name)
                .containsExactly("tools/call unknown", "unknown");
        assertThat(calls).extracting(FinishedSpan::failed).containsOnly(refused);
        assertThat(calls.get(0).attributes()).containsEntry("gen_ai.tool.name", "unknown");
        assertThat(calls.get(1).attributes()).containsEntry("mcp.method.name", "unknown");
        holdsNothingOf("planted");
    }

    @Test
    void aCallTheGatewayRefusesGivesOneSpanWithTheErrorAndNoRequest() throws Exception {
        judge = new McpGrantJudge(granted("read_a"), () -> granted("read_a"));

        assertThat(post(gateway(), "search", call(1, "write_a"))).contains("-32602");

        assertThat(traces).as("what reached the server").isEmpty();
        assertThat(telemetry.spans())
                .as("the call alone")
                .singleElement()
                .satisfies(
                        call -> {
                            assertThat(call.name()).isEqualTo("tools/call unknown");
                            assertThat(call.failed()).isTrue();
                            assertThat(call.attributes())
                                    .containsEntry("error.type", "-32602")
                                    .doesNotContainKey("http.response.status_code");
                        });
        assertThat(measures())
                .singleElement()
                .satisfies(
                        measure ->
                                assertThat(measure.attributes())
                                        .containsEntry("error.type", "-32602"));
    }

    @Test
    void aToolTheGrantNamesIsKnownBeforeAnyList() throws Exception {
        judge = new McpGrantJudge(granted("read_a"), () -> granted("read_a"));
        answers = request -> result(1, "");

        post(gateway(), "search", call(1, "read_a"));

        assertThat(calls()).extracting(FinishedSpan::name).containsExactly("tools/call read_a");
    }

    /** Harm: an agent makes up names that fit the pattern, and each reaches the collector. */
    @Test
    void aToolOnlyAPatternOfTheGrantCoversIsUnknown() throws Exception {
        final ToolRelease pattern = ToolRelease.of(Map.of("patterns", List.of("read_.*")));
        judge = new McpGrantJudge(pattern, () -> pattern);
        answers = request -> result(1, "");

        assertThat(post(gateway(), "search", call(1, "read_planted"))).startsWith("HTTP/1.1 200");

        assertThat(traces).as("the call went on, as the pattern covers it").hasSize(1);
        assertThat(calls()).extracting(FinishedSpan::name).containsExactly("tools/call unknown");
        holdsNothingOf("planted");
    }

    @Test
    void aToolAnEarlierGatewayOfTheTaskWasGivenIsKnown() throws Exception {
        lists(gateway(), "read_a");
        proxies.getFirst().close();
        final Path later = gateway();
        answers = request -> result(2, "");

        post(later, "search", call(2, "read_a"));
        post(later, "search", call(2, "planted-tool"));

        assertThat(calls().subList(1, 3))
                .extracting(FinishedSpan::name)
                .containsExactly("tools/call read_a", "tools/call unknown");
    }

    @Test
    void aCallsTimeIsMeasuredFromTheRequestToItsAnswer() throws Exception {
        answers =
                request -> {
                    try {
                        Thread.sleep(200);
                    } catch (final InterruptedException ex) {
                        throw new IllegalStateException(ex);
                    }
                    return result(1, "");
                };

        post(gateway(), "search", request(1, "ping", ""));

        assertThat(measures())
                .singleElement()
                .satisfies(
                        measure -> {
                            assertThat(measure.unit()).isEqualTo("s");
                            assertThat(measure.value()).as("seconds").isBetween(0.2, 60.0);
                        });
    }

    @Test
    void theAgentsTraceAndItsTasksAreLinksAndNeverAParent() throws Exception {
        answers = request -> result(1, "");

        send(
                gateway(),
                "search",
                "Traceparent: " + AGENTS + "\r\nTracestate: planted=marker-value\r\n",
                request(1, "ping", "\"_meta\":{\"traceparent\":\"" + AGENTS + "\"}"));

        final FinishedSpan call = calls().getFirst();
        assertThat(call.links())
                .as("the traces linked, each by its ids alone")
                .containsExactlyInAnyOrder(TASKS, AGENTS);
        assertThat(call.parentId()).as("a trace of its own").isNull();
        assertThat(AGENTS + TASKS).doesNotContain(call.traceId());
        assertThat(traces)
                .as("what the server is sent")
                .singleElement()
                .satisfies(
                        sent ->
                                assertThat(sent)
                                        .contains(call.traceId(), below(call).getFirst().spanId()));
        holdsNothingOf("planted", "marker");
    }

    @ParameterizedTest
    @ValueSource(strings = {"planted", "00-planted-0123456789abcdef-01", ""})
    void whatIsNoTraceIsNotLinked(final String sent) throws Exception {
        answers = request -> result(1, "");

        send(gateway(), "search", "Traceparent: " + sent + "\r\n", request(1, "ping", ""));

        assertThat(calls().getFirst().links()).containsExactly(TASKS);
    }

    @Test
    void aBatchGivesOneSpanForEachCallAndOneRequestBelowTheFirstThatGoesOn() throws Exception {
        judge = new McpGrantJudge(granted("read_a", "read_b"), () -> granted("read_a", "read_b"));
        answers = request -> "[" + result(3, "") + "," + result(2, "") + "]";

        post(
                gateway(),
                "search",
                "[" + call(1, "write_a") + "," + call(2, "read_a") + "," + call(3, "read_b") + "]");

        assertThat(calls())
                .extracting(FinishedSpan::name)
                .containsExactlyInAnyOrder(
                        "tools/call unknown", "tools/call read_a", "tools/call read_b");
        assertThat(traces).as("requests to the server").hasSize(1);
        assertThat(below(named("tools/call read_a"))).as("below the first").hasSize(1);
        assertThat(named("tools/call unknown").failed()).as("the refused one").isTrue();
        assertThat(named("tools/call read_b").failed()).as("another").isFalse();
        assertThat(calls())
                .as("no call stands below another")
                .allSatisfy(call -> assertThat(call.parentId()).isNull())
                .extracting(FinishedSpan::traceId)
                .doesNotHaveDuplicates();
    }

    @ParameterizedTest
    @CsvSource({
        "200, error -32602, -32602",
        "200, error -4111, unknown",
        "200, tool, tool_error",
        "200, none, 502",
        "200, cut, 502",
        "202, none, 502",
        "302, none, 302",
        "500, none, 500",
        "500, error -32603, -32603"
    })
    void aCallThatFailsSaysWithWhat(final int answered, final String how, final String error)
            throws Exception {
        status = answered;
        answers =
                request ->
                        switch (how) {
                            case "tool" -> result(1, "\"isError\":true");
                            case "none" -> "";
                            case "cut" -> "{\"planted";
                            default ->
                                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":"
                                            + how.substring(6)
                                            + ",\"message\":\"planted\"}}";
                        };

        post(gateway(), "search", request(1, "ping", ""));

        assertThat(calls())
                .singleElement()
                .satisfies(
                        call -> {
                            assertThat(call.failed()).isTrue();
                            assertThat(call.attributes())
                                    .containsEntry("error.type", error)
                                    .containsEntry("http.response.status_code", (long) answered);
                        });
        // With its sign, which no time and no id holds before digits like these.
        holdsNothingOf("planted", "-4111");
    }

    @Test
    void aStreamedAnswerEndsItsCallAlone() throws Exception {
        stream =
                out -> {
                    event(out, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}");
                    event(out, result(2, ""));
                };

        post(gateway(), "search", "[" + request(1, "ping", "") + "," + call(2, "a") + "]");

        assertThat(calls()).as("one span for each, ended once").hasSize(2);
        assertThat(named("tools/call unknown").failed()).as("the one answered").isFalse();
        assertThat(named("ping").attributes())
                .as("the one the stream ended without")
                .containsEntry("error.type", "502");
        assertThat(measures()).extracting(Measured::count).containsExactly(1L, 1L);
    }

    @Test
    void anAnswerThatCarriesTheKeyIsWithheldAndItsCallHasFailed() throws Exception {
        answers = request -> result(1, "\"text\":\"" + KEY + "\"");

        assertThat(post(gateway(), "search", request(1, "ping", ""))).doesNotContain(KEY);

        failedOnce();
    }

    @Test
    void aStreamCutOffForTheKeyInItFailsItsCall() throws Exception {
        stream = out -> event(out, result(1, "\"text\":\"" + KEY + "\""));

        assertThat(post(gateway(), "search", request(1, "ping", ""))).doesNotContain(KEY);

        failedOnce();
    }

    @Test
    void aCallNobodyWaitsForAnyLongerEndsAsFailed() throws Exception {
        stream = this::endless;
        try (SocketChannel task = waiting(gateway())) {
            assertThat(task.isOpen()).isTrue();
        }
        ended();

        failedOnce();
    }

    /** Harm: the task ends in the middle of a call, and the telemetry closes without it. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aGatewayThatClosesEndsItsOpenCallsByThen(final boolean reads) throws Exception {
        final CountDownLatch never = new CountDownLatch(1);
        stream =
                reads
                        ? out -> {
                            out.write(": waiting\n\n".getBytes(StandardCharsets.UTF_8));
                            out.flush();
                            await(never);
                        }
                        : this::endless;
        try (SocketChannel task = waiting(gateway())) {
            // Every buffer between the two is full once nothing more goes out.
            for (long before = -1; before != written.get(); Thread.sleep(500)) {
                before = written.get();
            }

            proxies.getFirst().close();

            assertThat(task.isOpen()).as("the task still waits").isTrue();
            failedOnce();
        } finally {
            never.countDown();
        }
    }

    private static void await(final CountDownLatch latch) {
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (final InterruptedException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private void endless(final OutputStream out) throws IOException {
        while (true) {
            out.write(": waiting\n\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            written.incrementAndGet();
        }
    }

    /** Sends a call and reads no more than the beginning of its answer. */
    private static SocketChannel waiting(final Path socket) throws IOException {
        final SocketChannel task = SocketChannel.open(UnixDomainSocketAddress.of(socket));
        Channels.newOutputStream(task)
                .write(
                        asPosted("search", "", request(1, "ping", ""))
                                .getBytes(StandardCharsets.UTF_8));
        assertThat(Channels.newInputStream(task).read()).as("the answer begins").isPositive();
        return task;
    }

    /** The answer may still come on a stream the task opens with the event's id. */
    @Test
    void aStreamThatEndsToBeResumedEndsItsCallWithoutAnError() throws Exception {
        stream = out -> out.write("id: 7\ndata:\n\n".getBytes(StandardCharsets.UTF_8));

        post(gateway(), "search", request(1, "ping", ""));

        assertThat(calls())
                .singleElement()
                .satisfies(
                        call -> {
                            assertThat(call.failed()).as("%s", call).isFalse();
                            assertThat(call.attributes())
                                    .containsEntry("http.response.status_code", 200L)
                                    .doesNotContainKey("error.type");
                        });
        assertThat(measures()).extracting(Measured::count).containsExactly(1L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"search", "own"})
    void anAnswerCutOffFailsItsCall(final String route) throws Exception {
        try (Destination cut =
                Destination.tcp(
                        out ->
                                out.write(
                                        ("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n"
                                                        + "Transfer-Encoding: chunked\r\n\r\n"
                                                        + "e\r\nid: 7\ndata:\n\n\n\r\n")
                                                .getBytes(StandardCharsets.UTF_8)))) {
            elsewhere = cut.address();

            post(gateway(), route, request(1, "ping", ""));

            failedOnce();
        }
    }

    @ParameterizedTest
    @CsvSource({
        "503, '', {}, false",
        "403, '', '{\"grant_type\":\"refresh_token\"}', true",
        "415, 'Content-Encoding: planted', {}, true"
    })
    void aRefusalAtTheTasksOwnEndpointIsACallThatFailed(
            final int refused, final String header, final String body, final boolean granted)
            throws Exception {
        if (!granted) {
            credential = null;
        }

        assertThat(send(gateway(), "own", header.isEmpty() ? "" : header + "\r\n", body))
                .startsWith("HTTP/1.1 " + refused);

        assertThat(telemetry.spans())
                .as("the call alone")
                .singleElement()
                .satisfies(
                        call -> {
                            assertThat(call.name()).isEqualTo("unknown");
                            assertThat(call.failed()).isTrue();
                            assertThat(call.attributes())
                                    .containsEntry("porelo.target", "own")
                                    .containsEntry("error.type", String.valueOf(refused));
                        });
        holdsNothingOf("planted");
    }

    /** An answer that comes on a stream opened again belongs to a call that is over by then. */
    @Test
    void aResumedStreamIsNoCall() throws Exception {
        stream = out -> event(out, result(1, ""));

        Destination.send(
                gateway(), "GET / HTTP/1.1\r\nAuthorization: Bearer porelo_search\r\n\r\n");

        assertThat(telemetry.spans())
                .as("the request alone")
                .extracting(FinishedSpan::name)
                .containsExactly("GET /{path}");
        assertThat(measures()).isEmpty();
    }

    private void ended() throws InterruptedException {
        for (int at = 0; at < 2000 && calls().isEmpty(); at++) {
            Thread.sleep(5);
        }
        assertThat(calls()).as("ended within ten seconds").isNotEmpty();
    }

    private void failedOnce() {
        assertThat(calls())
                .as("ended once")
                .singleElement()
                .satisfies(
                        call -> {
                            assertThat(call.failed()).as("%s", call).isTrue();
                            assertThat(call.attributes())
                                    .containsEntry("error.type", "502")
                                    .containsEntry("http.response.status_code", 200L);
                        });
        assertThat(measures()).extracting(Measured::count).containsExactly(1L);
        holdsNothingOf("planted");
    }

    private static void event(final OutputStream out, final String message) throws IOException {
        out.write(("data: " + message + "\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    @Test
    void aNotificationTheServerTakesHasNotFailed() throws Exception {
        status = 202;
        answers = request -> "";

        post(gateway(), "search", "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");

        assertThat(calls())
                .singleElement()
                .satisfies(call -> assertThat(call.failed()).as("%s", call).isFalse());
    }

    @Test
    void aWithheldAnswerToANotificationHasFailed() throws Exception {
        answers = request -> "{\"text\":\"" + KEY + "\"}";

        assertThat(
                        post(
                                gateway(),
                                "search",
                                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"))
                .startsWith("HTTP/1.1 502")
                .doesNotContain(KEY);

        failedOnce();
    }

    @Test
    void aRequestNobodyCouldReadIsOneUnknownCallThatFailed() throws Exception {
        assertThat(post(gateway(), "search", "planted")).startsWith("HTTP/1.1 400");

        assertThat(telemetry.spans())
                .singleElement()
                .satisfies(
                        call -> {
                            assertThat(call.name()).isEqualTo("unknown");
                            assertThat(call.failed()).isTrue();
                            assertThat(call.attributes()).containsEntry("error.type", "400");
                        });
        holdsNothingOf("planted");
    }

    @Test
    void aServerNobodyReachesIsACallThatFailed() throws Exception {
        final Path socket = gateway();
        server.stop(0);

        assertThat(post(socket, "search", request(1, "ping", ""))).startsWith("HTTP/1.1 502");

        assertThat(calls().getFirst().attributes())
                .containsEntry("error.type", "502")
                .doesNotContainKey("http.response.status_code");
    }

    @Test
    void aToolsNameTooLongIsUnknown() throws Exception {
        final String longest = "a".repeat(McpSpans.LONGEST);
        final Path socket = gateway();
        lists(socket, longest, longest + "a");
        answers = request -> result(2, "");

        post(socket, "search", call(2, longest));
        post(socket, "search", call(2, longest + "a"));

        assertThat(calls().subList(1, 3))
                .extracting(FinishedSpan::name)
                .containsExactly("tools/call " + longest, "tools/call unknown");
    }

    /** Harm: a server lists other tools at each request, and the measures grow without end. */
    @Test
    void onlySoManyToolsOfAServerAreRecordedByName() {
        final McpSpans spans = new McpSpans(telemetry, "", null);
        final Route route = Route.mcp("search", "https://a.invalid", "", "", null, McpJudge.PASS);
        for (int at = 0; at <= McpSpans.MOST; at++) {
            calledOnce(spans, route, "tool-" + at);
        }
        calledOnce(spans, route, "tool-0");

        final Map<String, Long> named =
                calls().stream()
                        .collect(Collectors.groupingBy(FinishedSpan::name, Collectors.counting()));
        assertThat(named)
                .as("the first ones by name, one called again still by its own")
                .hasSize(McpSpans.MOST + 1)
                .containsEntry("tools/call tool-0", 2L)
                .containsEntry("tools/call unknown", 1L);
    }

    private static void calledOnce(final McpSpans spans, final Route route, final String tool) {
        try (McpSpans.Calls calls =
                spans.calls(
                        route,
                        java.util.Objects.requireNonNull(
                                HttpHead.read(
                                        new java.io.ByteArrayInputStream(
                                                "POST / HTTP/1.1\r\n\r\n"
                                                        .getBytes(StandardCharsets.UTF_8)))),
                        listed -> true)) {
            calls.read(McpMessage.read(call(1, tool).getBytes(StandardCharsets.UTF_8)).messages());
        } catch (final Exception ex) {
            throw new AssertionError(ex);
        }
    }

    /** The task's own endpoint is only read for what is asked: its outcome is the HTTP status. */
    @ParameterizedTest
    @CsvSource({"200, false", "500, true"})
    void aCallOfTheTasksOwnEndpointIsASpanToo(final int answered, final boolean failed)
            throws Exception {
        status = answered;

        post(gateway(), "own", call(1, "planted-tool"));

        assertThat(calls())
                .singleElement()
                .satisfies(
                        call -> {
                            assertThat(call.name()).isEqualTo("tools/call unknown");
                            assertThat(call.attributes()).containsEntry("porelo.target", "own");
                            assertThat(call.failed()).isEqualTo(failed);
                            assertThat(below(call)).hasSize(1);
                        });
        holdsNothingOf("planted");
    }

    private List<FinishedSpan> calls() {
        return telemetry.spans().stream()
                .filter(span -> span.attributes().containsKey("mcp.method.name"))
                .sorted(java.util.Comparator.comparing(FinishedSpan::begun))
                .toList();
    }

    private FinishedSpan named(final String name) {
        return calls().stream().filter(call -> call.name().equals(name)).findFirst().orElseThrow();
    }

    /** The requests to the server that stand directly below a call. */
    private List<FinishedSpan> below(final FinishedSpan call) {
        return telemetry.spans().stream()
                .filter(span -> call.spanId().equals(span.parentId()))
                .filter(span -> span.traceId().equals(call.traceId()))
                .filter(span -> span.name().equals("POST /{path}"))
                .toList();
    }

    private List<Measured> measures() {
        return telemetry.measures().stream()
                .filter(measure -> measure.name().equals(MEASURE))
                .toList();
    }

    private void holdsNothingOf(final String... planted) {
        assertThat(telemetry.spans().toString() + telemetry.measures())
                .as("what a collector is given")
                .doesNotContain(planted)
                .doesNotContain(KEY, "porelo_");
        assertThat(telemetry.spans())
                .allSatisfy(
                        span ->
                                assertThat(AttributeKeys.ALL)
                                        .as("the agreed keys")
                                        .containsAll(span.attributes().keySet()));
    }

    /** Has the server give the task a list, so that its tools are known. */
    private void lists(final Path socket, final String... tools) {
        answers =
                request ->
                        result(
                                1,
                                IntStream.range(0, tools.length)
                                        .mapToObj(at -> "{\"name\":\"" + tools[at] + "\"}")
                                        .collect(Collectors.joining(",", "\"tools\":[", "]")));
        post(socket, "search", request(1, "tools/list", ""));
    }

    private static ToolRelease granted(final String... tools) {
        return ToolRelease.of(Map.of("tools", List.of(tools)));
    }

    private static String call(final int id, final String tool) {
        return request(
                id,
                "tools/call",
                "\"name\":\"" + tool + "\",\"arguments\":{\"q\":\"planted-argument\"}");
    }

    private static String request(final int id, final String method, final String params) {
        return "{\"jsonrpc\":\"2.0\",\"id\":%d,\"method\":\"%s\",\"params\":{%s}}"
                .formatted(id, method, params);
    }

    private static String result(final int id, final String members) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":{" + members + "}}";
    }

    private Path gateway() throws IOException {
        final Path task = Files.createDirectories(home.resolve("task-1"));
        final String upstream =
                elsewhere != null
                        ? elsewhere
                        : "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
        final VaultProxy proxy =
                new VaultProxy(
                        VaultProxy.Listening.on(task.resolve("gateway").resolve("s.sock")),
                        "http://127.0.0.1:1",
                        presented ->
                                new TokenExchange.Granted(
                                        credential, presented.substring("porelo_".length())),
                        "Authorization",
                        "",
                        null,
                        Map.of(),
                        Map.of(
                                "search",
                                Route.mcp(
                                        "search",
                                        upstream,
                                        "Authorization",
                                        "Bearer ",
                                        null,
                                        judge),
                                "other",
                                new Route(upstream, "Authorization", "Bearer ", null),
                                "own",
                                new Route(upstream, "Authorization", "Bearer ", null)
                                        .ownMcp("own")),
                        line -> {},
                        Path.of("/nonexistent"),
                        null,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT,
                        new McpJournal(
                                task.resolve(McpJournal.FILE), Clock.systemUTC(), line -> {}),
                        telemetry.observer(),
                        new McpSpans(telemetry, "task-1", TASKS));
        proxies.add(proxy);
        Thread.ofPlatform().daemon().start(proxy);
        return proxy.socket();
    }

    private static String post(final Path socket, final String route, final String message) {
        return send(socket, route, "", message);
    }

    /** Sends a message and reads to the connection's end, by which every span is closed. */
    private static String send(
            final Path socket, final String route, final String headers, final String message) {
        try {
            return Destination.send(socket, asPosted(route, headers, message));
        } catch (final IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private static String asPosted(final String route, final String headers, final String message) {
        return "POST / HTTP/1.1\r\nAuthorization: Bearer porelo_"
                + route
                + "\r\nContent-Type: application/json\r\n"
                + headers
                + "Content-Length: "
                + message.getBytes(StandardCharsets.UTF_8).length
                + "\r\n\r\n"
                + message;
    }
}
