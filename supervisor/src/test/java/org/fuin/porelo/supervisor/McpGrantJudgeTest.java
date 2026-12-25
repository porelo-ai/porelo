package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.project.ToolRelease;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.supervisor.VaultProxy.Route;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * What a task was granted of an MCP server outside of Porelo, held at the gateway. Harm: a call
 * nobody granted runs with the project's key, one task reads another's long call, or a server
 * spends the task's model.
 */
@Timeout(60)
class McpGrantJudgeTest {

    private static final String TOKEN = "porelo_search_phantom";

    private static final String KEY = "real-search-key";

    private static final String READ_A = "{\"name\":\"read_a\",\"inputSchema\":{\"n\":1}}";

    private static final String TOOLS = READ_A + ",{\"name\":\"read_b\"},{\"name\":\"write_a\"}";

    private static final String SAMPLING =
            "{\"jsonrpc\":\"2.0\",\"id\":\"s1\",\"method\":\"sampling/createMessage\","
                    + "\"params\":{\"messages\":[\"private\"]}}";

    /** What reached the server. */
    private record Asked(
            String method, @Nullable String key, @Nullable String session, String body) {}

    @TempDir Path home;

    private HttpServer server;

    private final List<Asked> asked = new CopyOnWriteArrayList<>();

    private final List<String> log = new CopyOnWriteArrayList<>();

    private final List<VaultProxy> proxies = new ArrayList<>();

    /** The answer to each message, by the message. */
    private volatile Function<Map<?, ?>, @Nullable String> answers = McpGrantJudgeTest::offered;

    /** Messages of the server ahead of its answers, or alone on a stream a GET opens. */
    private volatile List<String> ahead = List.of();

    private volatile boolean events;

    /** The trace headers of each message that is an answer of the client. */
    private final List<Map<String, String>> traces = new CopyOnWriteArrayList<>();

    /** The type each request was sent with. */
    private final List<String> types = new CopyOnWriteArrayList<>();

    /** Whether such a message is left without an answer until the test ends. */
    private volatile boolean silent;

    private final CountDownLatch over = new CountDownLatch(1);

    /** The status for a message that is an answer of the client. */
    private volatile int taken = 202;

    @BeforeEach
    void startTheServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::answer);
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    @AfterEach
    void stopAll() {
        over.countDown();
        proxies.forEach(VaultProxy::close);
        server.stop(0);
    }

    private void answer(final HttpExchange exchange) throws IOException {
        final String body =
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        final var headers = exchange.getRequestHeaders();
        asked.add(
                new Asked(
                        exchange.getRequestMethod(),
                        headers.getFirst("Authorization"),
                        headers.getFirst("Mcp-Session-Id")
                                + "/"
                                + headers.getFirst("MCP-Protocol-Version"),
                        body));
        types.add(String.valueOf(headers.getFirst("Content-Type")));
        exchange.getResponseHeaders().set("Mcp-Session-Id", "s-1");
        final Object read = body.isEmpty() ? List.of() : Json.parse(body);
        final boolean batch = read instanceof List<?>;
        final List<String> said = new ArrayList<>(ahead);
        boolean request = body.isEmpty();
        for (final Object each : batch ? (List<?>) read : List.of(read)) {
            if (((Map<?, ?>) each).get("method") == null) {
                final Map<String, String> trace = new TreeMap<>();
                for (final String name : List.of("traceparent", "tracestate", "baggage")) {
                    if (headers.getFirst(name) != null) {
                        trace.put(name, headers.getFirst(name));
                    }
                }
                traces.add(trace);
                if (silent) {
                    awaitTheEnd();
                }
                exchange.sendResponseHeaders(taken, -1);
                exchange.close();
                return;
            }
            final String answer = answers.apply((Map<?, ?>) each);
            if (answer != null) {
                request = true;
                said.add(answer);
            }
        }
        final StringBuilder out = new StringBuilder();
        if (!request) {
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
            return;
        }
        if (events || body.isEmpty() || !ahead.isEmpty()) {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            // Over several data lines, as a server may write any message.
            said.forEach(
                    each ->
                            out.append("id: e1\ndata: ")
                                    .append(each.replace(",\"", ",\ndata: \""))
                                    .append("\n\n"));
        } else {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            out.append(batch ? "[" + String.join(",", said) + "]" : said.getFirst());
        }
        exchange.sendResponseHeaders(200, 0);
        try (OutputStream stream = exchange.getResponseBody()) {
            stream.write(out.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private void awaitTheEnd() {
        try {
            over.await();
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /** A server with three tools, a resource, a template and a prompt. */
    private static @Nullable String offered(final Map<?, ?> message) {
        if (message.get("id") == null) {
            return null;
        }
        final String result =
                switch (String.valueOf(message.get("method"))) {
                    case "tools/list" ->
                            "\"tools\":[" + TOOLS + "],\"nextCursor\":\"p2\",\"ttlMs\":9";
                    case "resources/list" ->
                            "\"resources\":[{\"uri\":\"doc://one\"},{\"uri\":\"doc://two\"}]";
                    case "resources/templates/list" ->
                            "\"resourceTemplates\":[{\"uriTemplate\":\"doc://{a}\"},"
                                    + "{\"uriTemplate\":\"key://{a}\"}]";
                    case "prompts/list" -> "\"prompts\":[{\"name\":\"ask\"}]";
                    default -> "\"ran\":\"" + message.get("method") + "\"";
                };
        return result(message, result);
    }

    private static String result(final Map<?, ?> message, final String members) {
        return "{\"jsonrpc\":\"2.0\",\"id\":"
                + Json.write(message.get("id"))
                + ",\"result\":{"
                + members
                + "}}";
    }

    @Test
    void aGrantedToolIsListedAndCalledAndAnotherIsRefusedByNameBeforeItReachesTheServer()
            throws Exception {
        final Path socket = gateway("one", tools("read_a"));

        final Map<?, ?> list = one(post(socket, request(1, "tools/list", "")));
        final Map<?, ?> read = one(post(socket, call(2, "read_a")));
        final int before = asked.size();
        final Map<?, ?> write = one(post(socket, call(3, "write_a")));
        post(
                socket,
                "{\"jsonrpc\":\"2.0\",\"method\":\"tools/call\",\"params\":{\"name\":\"write_a\"}}");

        assertThat(list.get("result"))
                .as("the list: the granted tool as it came, and the other members")
                .isEqualTo(
                        Json.parse(
                                "{\"tools\":[" + READ_A + "],\"nextCursor\":\"p2\",\"ttlMs\":9}"));
        assertThat(read.get("result")).isEqualTo(Map.of("ran", "tools/call"));
        assertThat(write.get("id")).isEqualTo(3.0);
        assertThat(error(write)).contains("-32602", "write_a", "not granted");
        assertThat(asked).as("no request for it, with an id or without").hasSize(before);
        assertThat(Files.readString(home.resolve("one").resolve(McpJournal.FILE)))
                .contains("\"tool\":\"write_a\"", "\"outcome\":\"refused\"");
    }

    @Test
    void aListIsCutInEventsInABatchAndOnAResumedStreamAsInJson() throws Exception {
        final Path socket = gateway("one", tools("read_a"));
        events = true;
        final String event = post(socket, request(1, "tools/list", ""));
        events = false;
        final String batch =
                post(socket, "[" + request(1, "tools/list", "") + "," + call(2, "read_a") + "]");
        ahead =
                List.of(
                        result(
                                Map.of("id", 77),
                                "\"tools\":[" + TOOLS + "],\"prompts\":[{\"name\":\"ask\"}]"));
        final String resumed = get(socket, "Last-Event-ID: e1\r\n");

        for (final String answer : List.of(event, batch, resumed)) {
            assertThat(answer)
                    .startsWith("HTTP/1.1 200")
                    .contains("read_a")
                    .doesNotContain("read_b", "write_a", "\"ask\"");
        }
    }

    @Test
    void aServerWithoutAReleaseListsNothingAndNothingUnreadableGoesOn() throws Exception {
        final Path socket = gateway("one", ToolRelease.NOTHING);

        assertThat(one(post(socket, request(1, "tools/list", ""))).get("result"))
                .isEqualTo(Json.parse("{\"tools\":[],\"nextCursor\":\"p2\",\"ttlMs\":9}"));
        asked.clear();
        assertThat(error(one(post(socket, call(2, "read_a"))))).contains("read_a");
        for (final String body : List.of("no json", "{\"name\":\"read_a\"}", "[]")) {
            assertThat(post(socket, body)).as(body).startsWith("HTTP/1.1 400");
        }
        assertThat(asked).as("what reached the server").isEmpty();
        for (final String said :
                List.of(
                        "private",
                        "{\"private\":1}",
                        result(Map.of("id", 1), "\"Tools\":[\"private\"]"),
                        result(Map.of("id", 1), "\"tools\":{\"private\":1}"),
                        result(Map.of("id", 1), "\"private\":1"),
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{},\"result\":{\"tools\":[\"private\"]}}",
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":[\"private\"]}")) {
            answers = message -> said;
            for (final boolean framed : List.of(false, true)) {
                events = framed;
                assertThat(post(socket, request(1, "tools/list", "")))
                        .as(said)
                        .contains("\"error\"")
                        .doesNotContain("private");
            }
        }
    }

    @Test
    void theGrantsAreEachTasksOwn() throws Exception {
        final Path first = gateway("one", tools("read_a"));
        final Path second = gateway("two", tools("read_b"));

        assertThat(post(first, request(1, "tools/list", "")))
                .contains("read_a")
                .doesNotContain("read_b");
        assertThat(post(second, request(1, "tools/list", "")))
                .contains("read_b")
                .doesNotContain("read_a");
        assertThat(error(one(post(second, call(2, "read_a"))))).contains("read_a");
    }

    @Test
    void resourcesAndPromptsAreCutFromTheirListsAndRefusedByName() throws Exception {
        final Path socket =
                gateway(
                        "one",
                        ToolRelease.of(
                                Map.of("resources", Map.of("patterns", List.of("doc://[^t].*")))));

        assertThat(post(socket, request(1, "resources/list", "")))
                .contains("doc://one")
                .doesNotContain("doc://two");
        assertThat(post(socket, request(1, "resources/templates/list", "")))
                .contains("doc://{a}")
                .doesNotContain("key://");
        assertThat(one(post(socket, request(1, "prompts/list", ""))).get("result"))
                .isEqualTo(Map.of("prompts", List.of()));
        final String one = "\"uri\":\"doc://one\"";
        for (final String message :
                List.of(
                        request(1, "resources/read", one),
                        request(1, "resources/subscribe", one),
                        request(1, "resources/unsubscribe", one),
                        request(
                                1,
                                "completion/complete",
                                "\"ref\":{\"type\":\"ref/resource\"," + one + "}"),
                        request(
                                1,
                                "subscriptions/listen",
                                "\"notifications\":{\"resourceSubscriptions\":[\"doc://one\"],\"toolsListChanged\":true}"))) {
            assertThat(one(post(socket, message)).get("result")).as(message).isNotNull();
        }
        asked.clear();
        final String two = "\"uri\":\"doc://two\"";
        final Map<String, String> refused =
                Map.ofEntries(
                        Map.entry(request(1, "resources/read", two), "doc://two"),
                        Map.entry(request(1, "resources/subscribe", two), "doc://two"),
                        Map.entry(request(1, "resources/unsubscribe", two), "doc://two"),
                        Map.entry(request(1, "prompts/get", "\"name\":\"ask\""), "ask"),
                        Map.entry(
                                request(
                                        1,
                                        "completion/complete",
                                        "\"ref\":{\"type\":\"ref/prompt\",\"name\":\"ask\"}"),
                                "ask"),
                        Map.entry(
                                request(
                                        1,
                                        "completion/complete",
                                        "\"ref\":{\"type\":\"ref/resource\"," + two + "}"),
                                "doc://two"),
                        Map.entry(
                                request(
                                        1,
                                        "completion/complete",
                                        "\"ref\":{\"type\":\"ref/resource\","
                                                + one
                                                + ",\"name\":\"ask\"}"),
                                "completion/complete"),
                        Map.entry(
                                request(
                                        1,
                                        "subscriptions/listen",
                                        "\"notifications\":{\"resourceSubscriptions\":[\"doc://one\",\"doc://two\"]}"),
                                "doc://two"),
                        Map.entry(
                                request(
                                        1,
                                        "subscriptions/listen",
                                        "\"notifications\":{\"ResourceSubscriptions\":[\"doc://two\"]}"),
                                "ResourceSubscriptions"),
                        Map.entry(request(1, "subscriptions/listen", ""), "subscriptions/listen"));
        refused.forEach(
                (message, name) ->
                        assertThat(error(one(post(socket, message)))).as(message).contains(name));
        assertThat(asked).as("what reached the server").isEmpty();
    }

    @Test
    void onlyTheMethodsOfAClosedListGoOn() throws Exception {
        final Path socket = gateway("one", everything());
        for (final String method :
                List.of(
                        "tasks/list",
                        "tools/invented",
                        "Tools/call",
                        "roots/list",
                        "sampling/createMessage")) {
            assertThat(error(one(post(socket, request(1, method, "\"name\":\"read_a\"")))))
                    .as(method)
                    .contains("-32601", method);
        }
        final String endless = "x\u001b[2J" + "y".repeat(100_000);
        assertThat(error(one(post(socket, request(1, endless.replace("\u001b", "\\u001b"), "")))))
                .hasSizeLessThan(500)
                .doesNotContain("\u001b", "\\u001b");
        post(socket, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/invented\"}");
        assertThat(asked).as("what reached the server").isEmpty();

        for (final String method :
                List.of("initialize", "ping", "server/discover", "logging/setLevel")) {
            assertThat(one(post(socket, request(1, method, ""))).get("result"))
                    .isEqualTo(Map.of("ran", method));
        }
        for (final String message :
                List.of(
                        "\"method\":\"notifications/initialized\"",
                        "\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":1}",
                        "\"method\":\"notifications/progress\"",
                        "\"method\":\"notifications/roots/list_changed\"",
                        "\"id\":4,\"result\":{\"roots\":[]}")) {
            assertThat(post(socket, "{\"jsonrpc\":\"2.0\"," + message + "}"))
                    .as(message)
                    .startsWith("HTTP/1.1 202");
        }
        assertThat(asked).as("all of them reached the server").hasSize(9);
    }

    @Test
    void aMemberInAnotherSpellingThatALaxServerWouldReadIsRefused() throws Exception {
        final Path socket = gateway("one", tools("read_a"));
        for (final String message :
                List.of(
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{},\"Method\":\"tools/call\",\"params\":{\"name\":\"write_a\"}}",
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"Params\":{\"name\":\"write_a\"}}",
                        request(1, "tools/call", "\"Name\":\"write_a\""),
                        request(1, "tools/call", "\"name\":[\"write_a\"]"),
                        request(1, "tools/call", "\"name\":\"read_a\",\"name\":\"write_a\""),
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":[\"tools/call\"]}",
                        request(1, "tasks/get", "\"ta\u017fkId\":\"t-1\""))) {
            assertThat(post(socket, message)).as(message).doesNotContain("\"result\"");
        }
        final String call = call(1, "write_a");
        assertThat(
                        raw(
                                socket,
                                head(
                                                "POST",
                                                "Mcp-Name: read_a\r\nContent-Length: "
                                                        + call.length()
                                                        + "\r\n")
                                        + call))
                .as("a granted name in the header alone")
                .startsWith("HTTP/1.1 400");
        assertThat(asked).as("what reached the server").isEmpty();
    }

    @Test
    void aLongCallIsReachedByTheTaskThatMadeItAlone() throws Exception {
        final Path first = gateway("one", tools("read_a"));
        final Path second = gateway("two", tools("read_a"));
        answers =
                message ->
                        "tools/call".equals(message.get("method"))
                                ? result(message, "\"resultType\":\"task\",\"taskId\":\"new-1\"")
                                : offered(message);
        post(first, call(1, "read_a"));
        answers =
                message ->
                        "tools/call".equals(message.get("method"))
                                ? result(message, "\"task\":{\"taskId\":\"old-1\"}")
                                : offered(message);
        post(first, call(1, "read_a"));
        answers = McpGrantJudgeTest::offered;
        asked.clear();

        for (final String id : List.of("new-1", "old-1")) {
            for (final String method :
                    List.of("tasks/get", "tasks/result", "tasks/update", "tasks/cancel")) {
                final String message = request(1, method, "\"taskId\":\"" + id + "\"");
                assertThat(error(one(post(second, message)))).as(message).contains(id);
                assertThat(one(post(first, message)).get("result"))
                        .as(message)
                        .isEqualTo(Map.of("ran", method));
            }
            final String listen =
                    request(
                            1,
                            "subscriptions/listen",
                            "\"notifications\":{\"taskIds\":[\"" + id + "\"]}");
            assertThat(error(one(post(second, listen)))).contains(id);
            assertThat(one(post(first, listen)).get("result")).isNotNull();
        }
        assertThat(asked).as("the first task's alone").hasSize(10);
        assertThat(error(one(post(first, request(1, "tasks/get", ""))))).contains("tasks/get");
    }

    @Test
    void theIdsKeptAreBounded() throws Exception {
        final McpGrantJudge judge = new McpGrantJudge(tools("read_a"), () -> tools("read_a"));
        final McpMessage call = message(call(1, "read_a"));
        for (int at = 0; at <= McpGrantJudge.CALLS; at++) {
            judge.fromServer(
                    message(result(Map.of("id", 1), "\"task\":{\"taskId\":\"t" + at + "\"}")),
                    call);
        }

        assertThat(judge.fromTask(message(request(1, "tasks/get", "\"taskId\":\"t0\""))))
                .as("the oldest")
                .isInstanceOf(McpJudge.Refuse.class);
        assertThat(judge.fromTask(message(request(1, "tasks/get", "\"taskId\":\"t1\""))))
                .isEqualTo(new McpJudge.Pass());
    }

    @Test
    void ofABatchTheAllowedCallGoesOnOnceAndEachIdHasOneAnswer() throws Exception {
        final Path socket = gateway("one", tools("read_a"));
        for (final boolean framed : List.of(false, true)) {
            asked.clear();
            events = framed;

            final String answer =
                    post(socket, "[" + call(1, "read_a") + "," + call(2, "write_a") + "]");

            assertThat(asked)
                    .singleElement()
                    .satisfies(
                            request ->
                                    assertThat(request.body())
                                            .isEqualTo("[" + call(1, "read_a") + "]"));
            assertThat(answer.split("\"jsonrpc\"", -1)).as("two answers").hasSize(3);
            assertThat(answer).contains("\"ran\"", "write_a", "-32602");
        }
    }

    @Test
    void aSamplingRequestOnAStreamIsAnsweredToTheServerAndNeverReachesTheTask() throws Exception {
        final Path socket = gateway("one", tools("read_a"));
        post(socket, request(0, "initialize", ""));
        final String headers = "Mcp-Session-Id: s-1\r\nMCP-Protocol-Version: 2025-11-25\r\n";
        ahead =
                List.of(
                        SAMPLING,
                        "{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"tasks/list\"}",
                        "{\"jsonrpc\":\"2.0\",\"method\":\"sampling/createMessage\"}",
                        "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"elicitation/create\"}",
                        "{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"roots/list\"}",
                        "{\"jsonrpc\":\"2.0\",\"id\":11,\"method\":\"ping\"}",
                        "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/message\"}");
        asked.clear();

        final String stream = get(socket, headers);
        await(() -> asked.size() == 3);

        assertThat(stream)
                .contains("elicitation/create", "roots/list", "ping", "notifications/message")
                .doesNotContain("sampling", "private", "tasks/list");
        assertThat(asked.stream().skip(1))
                .as("the gateway's answers, in the stream's session and revision")
                .allSatisfy(
                        answer -> {
                            assertThat(answer.method()).isEqualTo("POST");
                            assertThat(answer.key()).isEqualTo("Bearer " + KEY);
                            assertThat(answer.session()).isEqualTo("s-1/2025-11-25");
                        })
                .extracting(
                        answer -> String.valueOf(((Map<?, ?>) Json.parse(answer.body())).get("id")))
                .containsExactlyInAnyOrder("s1", "8.0");
        assertThat(asked.toString()).contains("not granted", "-32601").doesNotContain("private");

        taken = 500;
        final Path journal = home.resolve("one").resolve(McpJournal.FILE);
        ahead = List.of(SAMPLING);
        get(socket, headers);
        await(() -> !journal().isEmpty());
        assertThat(Files.readAllLines(journal))
                .as("one line, and no second try")
                .singleElement()
                .satisfies(
                        line ->
                                assertThat(line)
                                        .contains("sampling/createMessage", "not delivered", "500")
                                        .doesNotContain("private", KEY, TOKEN));

        ahead = List.of(SAMPLING);
        assertThat(get(gateway("two", everything()), "")).as("granted").contains("sampling");
    }

    /** Harm: the task's text reaches the server as a trace, or the call is missing from ours. */
    @Test
    void theAnswerToTheServerIsACallOfItsOwnAndCarriesNothingOfTheTasksTrace() throws Exception {
        final Recorded calls = new Recorded();
        final Path socket =
                gateway("one", tools("read_a"), () -> tools("read_a"), LimitFactors.DEFAULT, calls);
        ahead = List.of(SAMPLING);

        get(
                socket,
                "traceparent: 00-0123456789abcdef0123456789abcdef-0123456789abcdef-01\r\n"
                        + "tracestate: planted=marker\r\nbaggage: planted=marker\r\n");
        await(() -> !traces.isEmpty());

        assertThat(traces)
                .as("the gateway's own trace alone")
                .containsExactly(Map.of("traceparent", Recorded.PARENT));
        await(() -> calls.requests().size() == 2 && calls.requests().getLast().closed());
        final Recorded.Request call = calls.requests().getLast();
        assertThat(call.route().method()).isEqualTo("POST");
        assertThat(call.route().target()).isEqualTo("search");
        assertThat(call.told()).contains("answered 202", "close");
    }

    /** Harm: a server that never answers holds every place, and no later refusal reaches it. */
    @Test
    @Timeout(20)
    void anAnswerTheServerNeverTakesIsGivenUpAfterTheServicesLimit() throws Exception {
        final Path socket =
                gateway(
                        "one",
                        tools("read_a"),
                        () -> tools("read_a"),
                        LimitFactors.parse("services=0.1"),
                        HttpObserver.NONE);
        silent = true;
        ahead = List.of(SAMPLING);

        get(socket, "");
        final Path journal = home.resolve("one").resolve(McpJournal.FILE);
        await(() -> Files.exists(journal) && !Files.readString(journal).isEmpty());

        assertThat(Files.readString(journal)).contains("sampling/createMessage", "not delivered");
    }

    @Test
    void aSamplingRequestInsideAResultEndsTheCallUnlessGranted() throws Exception {
        final Path socket = gateway("one", tools("read_a"));
        final String input = "\"resultType\":\"input_required\",\"inputRequests\":{\"a\":";
        final String sampling = input + SAMPLING + "}";
        for (final String members :
                List.of(
                        sampling,
                        input + "{\"method\":\"elicitation/create\"},\"b\":" + SAMPLING + "}",
                        sampling.replace("inputRequests", "InputRequests"),
                        input + "{\"method\":\"tools/call\"}}",
                        input + "\"private\"}",
                        "\"inputRequests\":[\"private\"]")) {
            answers = message -> result(message, members);
            assertThat(error(one(post(socket, call(1, "read_a")))))
                    .as(members)
                    .doesNotContain("private");
        }
        answers = message -> result(message, sampling);
        assertThat(error(one(post(socket, call(1, "read_a"))))).contains("sampling", "not granted");
        assertThat(one(post(gateway("two", everything()), call(1, "read_a"))).get("result"))
                .as("granted")
                .isNotNull();
        answers = message -> result(message, input + "{\"method\":\"elicitation/create\"}}");
        assertThat(one(post(socket, call(1, "read_a"))).get("result")).isNotNull();

        ahead =
                List.of(
                        "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/tasks\",\"params\":{"
                                + sampling
                                + "}}");
        assertThat(get(socket, "")).as("in a notification").doesNotContain("private");
    }

    /** Harm: what a person took out of the project file is still called by a running task. */
    @Test
    void aRunningTaskKeepsOnlyWhatTheFileStillReleasesAndGetsNothingMoreFromAWiderOne()
            throws Exception {
        final ToolRelease grant =
                ToolRelease.of(Map.of("tools", List.of("read_a", "write_a"), "sampling", true));
        final AtomicReference<@Nullable ToolRelease> file = new AtomicReference<>(grant);
        final Path socket = gateway("one", grant, file::get);
        assertThat(one(post(socket, call(1, "write_a"))).get("result")).isNotNull();

        file.set(tools("read_a"));
        asked.clear();
        assertThat(error(one(post(socket, call(2, "write_a"))))).contains("write_a", "not granted");
        assertThat(asked).as("no longer released").isEmpty();
        assertThat(post(socket, request(3, "tools/list", "")))
                .contains("read_a")
                .doesNotContain("write_a");
        answers = message -> result(message, "\"inputRequests\":{\"a\":" + SAMPLING + "}");
        assertThat(error(one(post(socket, call(4, "read_a"))))).contains("sampling");
        answers = McpGrantJudgeTest::offered;

        file.set(everything());
        assertThat(error(one(post(socket, call(5, "read_b"))))).contains("read_b", "not granted");
        assertThat(post(socket, request(6, "tools/list", "")))
                .contains("read_a", "write_a")
                .doesNotContain("read_b");
        assertThat(one(post(socket, call(7, "write_a"))).get("result")).isNotNull();
    }

    /** Harm: a file that is gone or broken leaves the task with all its start recorded. */
    @Test
    void withoutAProjectFileThatReadsNothingIsCalledListedOrSampled() throws Exception {
        final AtomicReference<@Nullable ToolRelease> file = new AtomicReference<>(everything());
        final Path socket = gateway("one", everything(), file::get);
        file.set(null);

        for (final String message :
                List.of(
                        call(1, "read_a"),
                        request(1, "resources/read", "\"uri\":\"doc://one\""),
                        request(1, "prompts/get", "\"name\":\"ask\""))) {
            assertThat(error(one(post(socket, message))))
                    .as(message)
                    .contains("-32603", "project file cannot be read");
        }
        assertThat(asked).as("what reached the server").isEmpty();
        assertThat(error(one(post(socket, request(1, "tools/list", "")))))
                .contains("project file cannot be read");
        ahead = List.of(SAMPLING);
        assertThat(get(socket, "")).doesNotContain("sampling");
        ahead = List.of();
        assertThat(one(post(socket, request(1, "ping", ""))).get("result")).isNotNull();
    }

    /** Harm: a pattern for one folder reads what lies outside it. */
    @Test
    void aPatternNeverPassesAnAddressThatClimbsOutOfIt() throws Exception {
        final Path socket =
                gateway(
                        "one",
                        ToolRelease.of(
                                Map.of(
                                        "resources",
                                        Map.of("patterns", List.of("file:///docs/.*")))));
        for (final String climbing : List.of("../secret", "%2e%2E/secret", "%252e./secret")) {
            final String uri = "\"uri\":\"file:///docs/" + climbing + "\"";
            for (final String message :
                    List.of(
                            request(1, "resources/read", uri),
                            request(1, "resources/subscribe", uri),
                            request(
                                    1,
                                    "completion/complete",
                                    "\"ref\":{\"type\":\"ref/resource\"," + uri + "}"))) {
                assertThat(post(socket, message)).as(message).contains("-32602", "not granted");
            }
        }
        assertThat(asked).as("what reached the server").isEmpty();
    }

    /** Harm: the journal names a call as answered whose answer the task never got. */
    @Test
    void aCallWhoseAnswerIsRefusedIsNotJournaledAsAnswered() throws Exception {
        final Path socket = gateway("one", tools("read_a"));
        answers = message -> result(message, "\"inputRequests\":{\"a\":" + SAMPLING + "}");
        post(socket, call(1, "read_a"));

        assertThat(journal())
                .singleElement()
                .satisfies(
                        line ->
                                assertThat(line)
                                        .contains("\"tool\":\"read_a\"", "answer refused", "-32600")
                                        .doesNotContain("\"answered\""));
    }

    /** Harm: with many streams a server has the gateway send without end. */
    @Test
    void theAnswersOnTheirWayToOneServerAreBoundedOverAllItsStreams() throws Exception {
        final Path socket = gateway("one", tools("read_a"));
        silent = true;
        ahead = java.util.Collections.nCopies(McpBack.AT_ONCE, SAMPLING);
        get(socket, "");
        await(() -> traces.size() == McpBack.AT_ONCE);
        get(socket, "");
        await(() -> traces.size() + journal().size() >= 2 * McpBack.AT_ONCE);

        assertThat(traces).as("on their way at once").hasSize(McpBack.AT_ONCE);
        assertThat(journal())
                .hasSize(McpBack.AT_ONCE)
                .allSatisfy(line -> assertThat(line).contains("not delivered"));
    }

    @Test
    void aListInAnotherShapeOnAResumedStreamDoesNotGoOn() throws Exception {
        final Path socket = gateway("one", tools("read_a"));
        for (final String list : List.of("{\"write_a\":{}}", "\"write_a\"", "null")) {
            ahead =
                    List.of(
                            result(
                                    Map.of("id", 77),
                                    "\"tools\":" + list + ",\"next\":\"write_a\""));
            assertThat(get(socket, "")).as(list).doesNotContain("write_a");
        }
    }

    /** Harm: a task tries every resource and method, and the journal holds no sign of it. */
    @Test
    void everyRefusedRequestIsALineWithoutTheNameAskedFor() throws Exception {
        final Path socket = gateway("one", tools("read_a"));
        final Map<String, String> refused = new java.util.LinkedHashMap<>();
        refused.put(request(1, "resources/read", "\"uri\":\"doc://marker\""), "resources/read");
        refused.put(request(1, "prompts/get", "\"name\":\"marker\""), "prompts/get");
        refused.put(request(1, "tasks/get", "\"taskId\":\"marker\""), "tasks/get");
        refused.put(request(1, "marker/invented", ""), "unknown");
        refused.put("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/marker\"}", "unknown");
        refused.put("{\"marker\"", "unknown");
        for (final String message : refused.keySet()) {
            post(socket, message);
        }
        final String ping = request(1, "ping", "");
        raw(
                socket,
                head("POST", "Mcp-Method: marker\r\nContent-Length: " + ping.length() + "\r\n")
                        + ping);
        refused.put("a header that differs", "ping");
        get(socket, "Mcp-Session-Id: marker\r\n");
        refused.put("another task's session", "unknown");

        final List<String> lines = journal();
        assertThat(lines)
                .as("one line each")
                .extracting(line -> String.valueOf(((Map<?, ?>) Json.parse(line)).get("method")))
                .containsExactlyElementsOf(refused.values());
        assertThat(lines)
                .allSatisfy(
                        line ->
                                assertThat(line)
                                        .contains(
                                                "\"server\":\"search\"", "refused", "\"code\":-32")
                                        .doesNotContain("marker"));
        assertThat(asked).as("what reached the server").isEmpty();
    }

    /** Harm: a server that goes by the task's charset reads another message than was judged. */
    @Test
    void theServerIsToldTheTypeThatWasReadAndNotTheTasksOwn() throws Exception {
        final Path socket = gateway("one", tools("read_a"));
        final String call = call(1, "read_a");
        raw(
                socket,
                "POST / HTTP/1.1\r\nAuthorization: Bearer "
                        + TOKEN
                        + "\r\nContent-Type: application/json; charset =utf-7\r\nContent-Length: "
                        + call.length()
                        + "\r\n\r\n"
                        + call);

        assertThat(types).containsExactly("application/json");
    }

    /** Harm: the task grants the server what the gateway has just turned down. */
    @Test
    void anAnswerOfTheTaskToARequestTheGatewayAnsweredItselfIsDropped() throws Exception {
        final Path socket = gateway("one", tools("read_a"));
        final String answer = "{\"jsonrpc\":\"2.0\",\"id\":\"s1\",\"result\":{\"role\":\"user\"}}";
        ahead = List.of(SAMPLING);
        get(socket, "");
        await(() -> traces.size() == 1);
        asked.clear();

        assertThat(post(socket, answer)).startsWith("HTTP/1.1 202");
        assertThat(asked).as("what reached the server").isEmpty();

        ahead = List.of("{\"jsonrpc\":\"2.0\",\"id\":\"s1\",\"method\":\"roots/list\"}");
        get(socket, "");
        asked.clear();
        post(socket, answer);
        assertThat(asked).as("the id asked again, for what passes").hasSize(1);
    }

    /** Harm: a server names another task's long call in any answer, and the task reaches it. */
    @Test
    void anIdInTheAnswerToAnotherMethodIsNoCallOfTheTask() throws Exception {
        final Path socket = gateway("one", tools("read_a"));
        answers = message -> result(message, "\"task\":{\"taskId\":\"other-1\"}");
        post(socket, request(1, "ping", ""));

        assertThat(error(one(post(socket, request(2, "tasks/get", "\"taskId\":\"other-1\"")))))
                .contains("other-1");
    }

    private List<String> journal() throws IOException {
        final Path journal = home.resolve("one").resolve(McpJournal.FILE);
        return Files.exists(journal) ? Files.readAllLines(journal) : List.of();
    }

    private static ToolRelease tools(final String... names) {
        return ToolRelease.of(Map.of("tools", List.of(names)));
    }

    private static ToolRelease everything() {
        final Map<String, Object> all = Map.of("patterns", List.of("(?s).*"));
        return ToolRelease.of(
                Map.of(
                        "patterns",
                        List.of("(?s).*"),
                        "resources",
                        all,
                        "prompts",
                        all,
                        "sampling",
                        true));
    }

    private static void await(final java.util.concurrent.Callable<Boolean> met) throws Exception {
        while (!met.call()) {
            Thread.sleep(10);
        }
    }

    private static McpMessage message(final String text) throws Exception {
        return McpMessage.read(text.getBytes(StandardCharsets.UTF_8)).messages().getFirst();
    }

    private static String request(final int id, final String method, final String params) {
        return "{\"jsonrpc\":\"2.0\",\"id\":%d,\"method\":\"%s\",\"params\":{%s}}"
                .formatted(id, method, params);
    }

    private static String call(final int id, final String tool) {
        return request(id, "tools/call", "\"name\":\"" + tool + "\"");
    }

    private static String error(final Map<?, ?> answer) {
        assertThat(answer.get("error")).as("an error in %s", answer.keySet()).isNotNull();
        assertThat(answer.get("result")).isNull();
        return ((Map<?, ?>) answer.get("error")).get("code").toString().replace(".0", "")
                + " "
                + ((Map<?, ?>) answer.get("error")).get("message");
    }

    /** The one message an answer in JSON holds. */
    private static Map<?, ?> one(final String answer) {
        assertThat(answer).startsWith("HTTP/1.1 200");
        final String body = answer.substring(answer.indexOf("\r\n\r\n") + 4);
        return (Map<?, ?>)
                Json.parse(
                        answer.contains("Transfer-Encoding: chunked")
                                ? body.substring(
                                        body.indexOf("\r\n") + 2, body.lastIndexOf("\r\n0\r\n"))
                                : body);
    }

    /** Starts a task's gateway, as one is started for each task. */
    private Path gateway(final String task, final ToolRelease grant) {
        return gateway(task, grant, () -> grant);
    }

    /** One whose project file may release something else by now. */
    private Path gateway(
            final String task,
            final ToolRelease grant,
            final Supplier<@Nullable ToolRelease> released) {
        return gateway(task, grant, released, LimitFactors.DEFAULT, HttpObserver.NONE);
    }

    private Path gateway(
            final String task,
            final ToolRelease grant,
            final Supplier<@Nullable ToolRelease> released,
            final LimitFactors limits,
            final HttpObserver observer) {
        final Path socket = home.resolve(task).resolve("s" + proxies.size() + ".sock");
        final VaultProxy proxy =
                new VaultProxy(
                        VaultProxy.Listening.on(socket),
                        "http://127.0.0.1:1",
                        presented ->
                                TOKEN.equals(presented)
                                        ? new TokenExchange.Granted(KEY, "search")
                                        : new TokenExchange.Rejected(),
                        "Authorization",
                        "",
                        null,
                        Map.of(),
                        Map.of(
                                "search",
                                Route.mcp(
                                        "search",
                                        "http://127.0.0.1:"
                                                + server.getAddress().getPort()
                                                + "/mcp",
                                        "Authorization",
                                        "Bearer ",
                                        null,
                                        new McpGrantJudge(grant, released))),
                        log::add,
                        Path.of("/nonexistent"),
                        null,
                        limits,
                        new McpJournal(
                                home.resolve(task).resolve(McpJournal.FILE),
                                Clock.systemUTC(),
                                log::add),
                        observer,
                        McpSpans.NONE);
        proxies.add(proxy);
        Thread.ofPlatform().daemon().start(proxy);
        return socket;
    }

    private static String post(final Path socket, final String message) {
        return raw(
                socket,
                head(
                                "POST",
                                "Content-Length: "
                                        + message.getBytes(StandardCharsets.UTF_8).length
                                        + "\r\n")
                        + message);
    }

    private static String get(final Path socket, final String headers) {
        return raw(socket, head("GET", headers));
    }

    private static String head(final String method, final String headers) {
        return method
                + " / HTTP/1.1\r\nAuthorization: Bearer "
                + TOKEN
                + "\r\nContent-Type: application/json\r\n"
                + headers
                + "\r\n";
    }

    private static String raw(final Path socket, final String request) {
        try (SocketChannel channel = SocketChannel.open(UnixDomainSocketAddress.of(socket))) {
            channel.write(ByteBuffer.wrap(request.getBytes(StandardCharsets.UTF_8)));
            return new String(
                    Channels.newInputStream(channel).readAllBytes(), StandardCharsets.UTF_8);
        } catch (final IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }
}
