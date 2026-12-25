package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.supervisor.VaultProxy.Route;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * An MCP server outside of Porelo behind the gateway. Harm: a request that reaches another address
 * with the key, another task's session read, a call the server reads differently than the gateway,
 * or a tool that changed unseen.
 */
@Timeout(60)
class VaultProxyMcpTest {

    private static final String TOKEN = "porelo_search_phantom";

    private static final String QUERY_TOKEN = "porelo_query";

    private static final String BROKEN_TOKEN = "porelo_broken";

    /** A key no header can hold. */
    private static final String BROKEN_KEY = "secret-half\u0001other-half";

    private static final String OPEN_TOKEN = "porelo_docs_phantom";

    private static final String OTHER_TOKEN = "porelo_other_phantom";

    private static final String OWN_TOKEN = "porelo_own_phantom";

    private static final String KEY = "real-search-key";

    private static final String TOOLS =
            "{\"name\":\"read_a\",\"description\":\"A\",\"inputSchema\":{\"type\":\"object\"}}";

    /** What the server is asked. */
    private record Asked(String target, String method, @Nullable String key, String body) {}

    /** What it answers. */
    private record Said(int status, @Nullable String type, List<String> parts, String... headers) {}

    @TempDir Path home;

    private HttpServer server;

    private final List<Asked> asked = new CopyOnWriteArrayList<>();

    /** The names of the headers each request arrived with. */
    private final List<java.util.Set<String>> headers = new CopyOnWriteArrayList<>();

    private final List<String> log = new CopyOnWriteArrayList<>();

    private final List<VaultProxy> proxies = new ArrayList<>();

    private volatile Function<Asked, Said> answers = request -> json("{}");

    /** Whether the server promises more than it sends and then ends the connection. */
    private volatile boolean cut;

    private McpJudge judge = McpJudge.PASS;

    private final Recorded observed = new Recorded();

    @BeforeEach
    void startTheServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::answer);
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    @AfterEach
    void stopAll() {
        proxies.forEach(VaultProxy::close);
        server.stop(0);
    }

    private void answer(final HttpExchange exchange) throws IOException {
        final Asked request =
                new Asked(
                        exchange.getRequestURI().toString(),
                        exchange.getRequestMethod(),
                        exchange.getRequestHeaders().getFirst("Authorization"),
                        new String(
                                exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        asked.add(request);
        headers.add(java.util.Set.copyOf(exchange.getRequestHeaders().keySet()));
        final Said said = answers.apply(request);
        for (int at = 0; at < said.headers().length; at += 2) {
            exchange.getResponseHeaders().set(said.headers()[at], said.headers()[at + 1]);
        }
        if (said.type() != null) {
            exchange.getResponseHeaders().set("Content-Type", said.type());
        }
        exchange.sendResponseHeaders(said.status(), cut ? 1000 : said.parts().isEmpty() ? -1 : 0);
        try (exchange;
                OutputStream out = exchange.getResponseBody()) {
            for (final String part : said.parts()) {
                out.write(part.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        }
    }

    @Test
    void aListAndACallLeaveOneLineEachAndOverAnotherRouteNone() throws Exception {
        answers =
                request ->
                        json(
                                request.body().contains("tools/list")
                                        ? list(1, TOOLS)
                                        : result(2, "\"content\":[{\"text\":\"private-result\"}]"));
        final Path socket = gateway("one");

        final String listed = post(socket, TOKEN, request(1, "tools/list", ""));
        final String call =
                request(2, "tools/call", "\"name\":\"read_a\",\"arguments\":{\"q\":\"private\"}");
        final String called = post(socket, TOKEN, call);
        post(socket, OTHER_TOKEN, request(3, "tools/list", ""));
        post(socket, OTHER_TOKEN, call);

        assertThat(body(listed)).as("the list, byte for byte").isEqualTo(list(1, TOOLS));
        assertThat(body(called)).as("the result").contains("private-result");
        assertThat(asked.get(1))
                .as("the call")
                .isEqualTo(new Asked("/mcp", "POST", "Bearer " + KEY, call));
        final List<Map<?, ?>> lines = journal("one");
        assertThat(lines).as("one line each").hasSize(2);
        assertThat(lines.get(0).get("event")).as("the list").isEqualTo("list");
        assertThat(lines.get(0).get("server")).as("whose").isEqualTo("search");
        assertThat(lines.get(0).get("digest").toString()).as("its digest").hasSize(64);
        assertThat(lines.get(1))
                .as("the call")
                .isEqualTo(
                        Map.of(
                                "time",
                                "2026-01-02T03:04:05Z",
                                "server",
                                "search",
                                "event",
                                "call",
                                "tool",
                                "read_a",
                                "argument_bytes",
                                15.0,
                                "outcome",
                                "answered"));
        assertThat(text("one") + log)
                .as("no argument, result or token")
                .doesNotContain("private", KEY, TOKEN);
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file("one"))))
                .as("the owner's alone")
                .isEqualTo("rw-------");
    }

    @Test
    void aServerWithoutAKeyIsReachedWithTheTokenAndNothingIsAttached() throws Exception {
        answers = request -> json(list(1, TOOLS));
        final Path socket = gateway("one");

        assertThat(post(socket, OPEN_TOKEN, request(1, "tools/list", "")))
                .startsWith("HTTP/1.1 200");
        assertThat(post(socket, "porelo_wrong", request(1, "tools/list", "")))
                .startsWith("HTTP/1.1 401");

        assertThat(asked)
                .singleElement()
                .satisfies(request -> assertThat(request.key()).as("no key").isNull());
    }

    @Test
    void anotherAddressOrMethodIsRefusedBeforeTheKeyIsAttached() throws Exception {
        final Path socket = gateway("one");
        final String message = request(1, "tools/list", "");
        for (final String target :
                List.of("/../admin", "/admin", "/?x=1", "/?", "//", "/%2e%2e/admin", "/mcp")) {
            assertThat(send(socket, "POST", target, TOKEN, message))
                    .as(target)
                    .startsWith("HTTP/1.1 404");
        }
        assertThat(send(socket, "PUT", "/", TOKEN, message)).startsWith("HTTP/1.1 405");

        assertThat(asked).as("what reached the server").isEmpty();
    }

    @Test
    void whatTwoReadersCouldTakeForTwoMessagesIsRefused() throws Exception {
        final Path socket = gateway("one");
        final String open = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\"";
        for (final String message :
                List.of(
                        open + ",\"params\":{\"name\":\"a\"},\"params\":{\"name\":\"b\"}}",
                        open
                                + ",\"params\":{\"name\":\"a\",\"arguments\":{\"x\":{\"y\":1,\"y\":2}}}}",
                        open + ",\"params\":{\"name\":\"a\"},\"Params\":{\"name\":\"b\"}}",
                        open + ",\"params\":{\"name\":\"a\",\"Name\":\"b\"}}",
                        open + ",\"params\":{\"name\":\"a\",\"n\\u0061me\":\"b\"}}",
                        "[" + open + "}," + open + "}]",
                        "[]",
                        "{\"id\":1,\"method\":\"tools/list\"}",
                        "not json",
                        "")) {
            assertThat(post(socket, TOKEN, message)).as(message).startsWith("HTTP/1.1 400");
        }
        assertThat(
                        raw(
                                socket,
                                "POST / HTTP/1.1\r\nAuthorization: Bearer "
                                        + TOKEN
                                        + "\r\nContent-Type: application/json; charset=utf-7\r\nContent-Length: 2\r\n\r\n{}"))
                .as("another character set")
                .startsWith("HTTP/1.1 415");

        assertThat(asked).as("what reached the server").isEmpty();
        assertThat(Files.readAllLines(file("one")))
                .as("a line for each, without what it said")
                .hasSize(11)
                .allSatisfy(
                        line ->
                                assertThat(line)
                                        .contains("\"method\":\"unknown\"", "refused")
                                        .doesNotContain("tool"));
    }

    /** Harm: a server that goes by the header runs the tool the judge never saw. */
    @ParameterizedTest
    @CsvSource({"read_a, write_a", "write_a, read_a"})
    void aToolInTheHeaderThatIsNotTheMessagesIsRefusedWhicheverIsGranted(
            final String called, final String header) throws Exception {
        judge = withoutWriting();
        answers = request -> json(result(1, "\"content\":[]"));

        final String said =
                raw(
                        gateway("one"),
                        withHeaders(
                                request(1, "tools/call", "\"name\":\"" + called + "\""),
                                "Mcp-Name: " + header));

        assertThat(said).startsWith("HTTP/1.1 400").contains("-32020");
        assertThat(asked).as("what reached the server").isEmpty();
    }

    @Test
    void aRequestWithoutTheHeadersPasses() throws Exception {
        judge = withoutWriting();
        answers = request -> json(result(1, "\"content\":[]"));
        final String call = request(1, "tools/call", "\"name\":\"read_a\"");

        assertThat(raw(gateway("one"), withHeaders(call))).startsWith("HTTP/1.1 200");
        assertThat(asked).as("what reached the server").hasSize(1);
    }

    @Test
    void aHeaderThatFitsNoSingleRequestIsRefusedAndOneThatFitsPasses() throws Exception {
        final Path socket = gateway("one");
        final String call = request(1, "tools/call", "\"name\":\"read_ä\"");
        final String unnamed = request(2, "tools/call", "");
        answers = request -> json(result(1, "\"content\":[]"));

        final String get = "GET / HTTP/1.1\r\nAuthorization: Bearer " + TOKEN + "\r\n";
        for (final String wrong :
                List.of(
                        withHeaders(call, "Mcp-Method: tools/list"),
                        withHeaders(unnamed, "Mcp-Name: write_a"),
                        withHeaders("[" + call + "]", "Mcp-Method: tools/call"),
                        withHeaders("[" + call + "]", "Mcp-Name: write_a"),
                        withHeaders(result(3, "\"ok\":1"), "Mcp-Method: tools/call"),
                        withHeaders(request(4, "tools/list", ""), "Mcp-Name: write_a"),
                        withHeaders(request(5, "tasks/get", "\"taskId\":\"t-1\""), "Mcp-Name: t-2"),
                        get + "Mcp-Method: tools/call\r\n\r\n",
                        get.replace("GET", "DELETE") + "Mcp-Name: write_a\r\n\r\n")) {
            assertThat(raw(socket, wrong)).as(wrong).startsWith("HTTP/1.1 400");
        }
        assertThat(asked).as("what reached the server").isEmpty();
        final String encoded =
                java.util.Base64.getEncoder()
                        .encodeToString("read_ä".getBytes(StandardCharsets.UTF_8));
        assertThat(
                        raw(
                                socket,
                                withHeaders(
                                        call,
                                        "Mcp-Method: tools/call",
                                        "Mcp-Name: =?base64?" + encoded + "?=")))
                .startsWith("HTTP/1.1 200");
        assertThat(
                        raw(
                                socket,
                                withHeaders(
                                        request(1, "tasks/get", "\"taskId\":\"t-1\""),
                                        "Mcp-Name: t-1")))
                .as("the name of a task's method is the task's id")
                .startsWith("HTTP/1.1 200");
    }

    /** Harm: the runtime's own refusal quotes the key into the gateway's log. */
    @Test
    void aKeyOrHeaderThatCannotBeSentIsRefusedWithoutBeingRepeated() throws Exception {
        final Path socket = gateway("one");
        final String call = request(1, "tools/call", "\"name\":\"read_a\"");
        final List<String> uncaught = new CopyOnWriteArrayList<>();
        final Thread.UncaughtExceptionHandler before = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, ex) -> uncaught.add(ex.toString()));
        final String key;
        final String header;
        try {
            key = post(socket, BROKEN_TOKEN, call);
            header = raw(socket, withHeaders(call, "Mcp-Param-Q: private\u0001value"));
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before);
        }

        assertThat(key).startsWith("HTTP/1.1 400");
        assertThat(header).startsWith("HTTP/1.1 400");
        assertThat(uncaught).isEmpty();
        assertThat(key + header + log + text("one"))
                .doesNotContain("secret-half", "other-half", "private");
        assertThat(asked).as("what reached the server").isEmpty();
        assertThat(journal("one").stream().map(line -> String.valueOf(line.get("outcome"))))
                .as("the calls went nowhere")
                .containsExactly("no answer", "no answer");
    }

    /** Harm: the task reads the server's key out of an answer. */
    @Test
    void anAnswerThatCarriesTheKeyIsWithheldInEveryFormAndNotJournaledAsGiven() throws Exception {
        final Path socket = gateway("one");
        final String call = request(1, "tools/call", "\"name\":\"read_a\"");
        final String base64 =
                java.util.Base64.getEncoder().encodeToString(KEY.getBytes(StandardCharsets.UTF_8));
        final StringBuilder escaped = new StringBuilder();
        final StringBuilder percent = new StringBuilder();
        KEY.chars()
                .forEach(
                        each -> {
                            escaped.append(String.format("\\u%04x", each));
                            percent.append(String.format("%%%02x", each));
                        });
        final List<Said> carrying = new ArrayList<>();
        for (final String form : List.of(KEY, base64, escaped.toString(), percent.toString())) {
            final String said = result(1, "\"echo\":\"" + form + "\"");
            carrying.add(json(said));
            carrying.add(events("data: " + said + "\n\n"));
        }
        carrying.add(events(": " + KEY + "\n\n"));
        carrying.add(
                new Said(200, "application/json", List.of(result(1, "")), "X-Echo", "a " + KEY));
        carrying.add(new Said(400, "text/plain", List.of("x"), "X-Echo", KEY));

        for (final Said said : carrying) {
            answers = request -> said;
            assertThat(post(socket, TOKEN, call))
                    .as("%s", said)
                    .startsWith("HTTP/1.1 502")
                    .contains("carried its key")
                    .doesNotContain(KEY, base64, escaped, percent);
        }
        answers =
                request ->
                        events(
                                "data: {\"jsonrpc\":\"2.0\",\"method\":\"a\"}\n\n",
                                "id: " + KEY + "\n\n");
        assertThat(post(socket, TOKEN, call))
                .as("a later event ends the stream")
                .startsWith("HTTP/1.1 200")
                .doesNotContain(KEY)
                .doesNotEndWith("0\r\n\r\n");
        assertThat(journal("one"))
                .hasSize(carrying.size() + 1)
                .allSatisfy(line -> assertThat(line.get("outcome")).isEqualTo("no answer"));
        assertThat(log.toString()).doesNotContain(KEY);
    }

    @Test
    void anAnswerThatLeadsElsewhereIsNotPassedOn() throws Exception {
        answers =
                request ->
                        new Said(
                                307,
                                null,
                                List.of(),
                                "Location",
                                "http://other.example/?api_key=" + KEY);

        final String said = post(gateway("one"), QUERY_TOKEN, request(1, "tools/list", ""));

        assertThat(asked.getFirst().target()).as("the key goes where declared").contains(KEY);
        assertThat(said)
                .startsWith("HTTP/1.1 502")
                .doesNotContain(KEY, "other.example", "Location");
    }

    /** Harm: a server whose tools take a token cannot be used at all. */
    @Test
    void aListWhoseSchemaNamesATokensFieldGoesOn() throws Exception {
        final String tools = TOOLS.replace("{\"type\":\"object\"}", "{\"access_token\":{}}");
        final Path socket = gateway("one");

        answers = request -> json(list(1, tools));
        assertThat(body(post(socket, TOKEN, request(1, "tools/list", ""))))
                .isEqualTo(list(1, tools));
        answers = request -> events("data: " + list(1, tools) + "\n\n");
        assertThat(post(socket, TOKEN, request(1, "tools/list", ""))).contains("access_token");
        assertThat(journal("one")).hasSize(2);
    }

    /** Harm: the journal says a call was answered whose answer the task never got. */
    @Test
    void aCallIsNotJournaledAsAnsweredWhenALaterMessageWithholdsTheAnswer() throws Exception {
        answers =
                request ->
                        json("[" + result(1, "\"ok\":1") + "," + result(2, "\"tools\":[{}]") + "]");

        final String said =
                post(
                        gateway("one"),
                        TOKEN,
                        "["
                                + request(1, "tools/call", "\"name\":\"read_a\"")
                                + ","
                                + request(2, "tools/list", "")
                                + "]");

        assertThat(said).startsWith("HTTP/1.1 502");
        assertThat(journal("one"))
                .singleElement()
                .satisfies(line -> assertThat(line.get("outcome")).isEqualTo("no answer"));
    }

    /** Harm: the journal says given, and hides a changed list, though the connection was cut. */
    @Test
    void whatWasReadBesideAnEventThatCutsTheStreamIsNotJournaledAsGiven() throws Exception {
        final Path socket = gateway("one");
        final String bad = "data: {\n\n";

        answers = request -> events("data: " + result(1, "\"ok\":1") + "\n\n" + bad);
        final String call = post(socket, TOKEN, request(1, "tools/call", "\"name\":\"read_a\""));
        answers = request -> events("data: " + list(2, TOOLS) + "\n\n" + bad);
        final String withheld = post(socket, TOKEN, request(2, "tools/list", ""));

        assertThat(call).doesNotContain("\"ok\":1");
        assertThat(withheld).doesNotContain("read_a");
        assertThat(journal("one"))
                .as("neither the call's answer nor the list reached the task")
                .singleElement()
                .satisfies(line -> assertThat(line.get("outcome")).isEqualTo("no answer"));
    }

    @Test
    void onlyTheHeadersTheProtocolNamesReachTheServer() throws Exception {
        answers = request -> json(result(1, ""));

        final String said =
                raw(
                        gateway("one"),
                        withHeaders(
                                request(1, "tools/call", "\"name\":\"read_a\""),
                                "Accept: application/json",
                                "MCP-Protocol-Version: 2026-07-28",
                                "Mcp-Method: tools/call",
                                "Mcp-Name: read_a",
                                "Mcp-Param-Q: 1",
                                "User-Agent: a",
                                "Cookie: a=b",
                                "X-Forwarded-For: 10.0.0.1",
                                "X-HTTP-Method-Override: DELETE",
                                "Mcp-Other: 1"));

        assertThat(said).startsWith("HTTP/1.1 200");
        assertThat(headers.getFirst().stream().map(each -> each.toLowerCase(java.util.Locale.ROOT)))
                .contains(
                        "accept",
                        "content-type",
                        "mcp-protocol-version",
                        "mcp-method",
                        "mcp-name",
                        "mcp-param-q",
                        "user-agent")
                .doesNotContain("cookie", "x-forwarded-for", "x-http-method-override", "mcp-other");
    }

    /** Harm: a reader that ignores case runs what this one never saw. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"Params\":{}}",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"param\u017f\":{}}",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{},\"Method\":\"tools/call\"}",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"Name\":\"write_a\"}}"
            })
    void aMemberOfTheProtocolInAnotherCaseIsRefused(final String message) throws Exception {
        assertThat(post(gateway("one"), TOKEN, message)).startsWith("HTTP/1.1 400");
        assertThat(asked).as("what reached the server").isEmpty();
    }

    @Test
    void aListInAnotherCaseDoesNotGoOnUnread() throws Exception {
        answers = request -> json(list(1, TOOLS).replace("\"tools\"", "\"Tools\""));

        assertThat(post(gateway("one"), TOKEN, request(1, "tools/list", "")))
                .startsWith("HTTP/1.1 502")
                .doesNotContain("read_a");
    }

    private static String withHeaders(final String body, final String... headers) {
        return "POST / HTTP/1.1\r\nAuthorization: Bearer "
                + TOKEN
                + "\r\nContent-Type: application/json\r\n"
                + String.join("", List.of(headers).stream().map(each -> each + "\r\n").toList())
                + "Content-Length: "
                + body.getBytes(StandardCharsets.UTF_8).length
                + "\r\n\r\n"
                + body;
    }

    private static McpJudge withoutWriting() {
        return new McpJudge() {
            @Override
            public Decision fromTask(final McpMessage message) {
                return "write_a".equals(message.name())
                        ? new Refuse(-32602, "write_a is not granted")
                        : new Pass();
            }

            @Override
            public Decision fromServer(
                    final McpMessage message, final @Nullable McpMessage request) {
                return new Pass();
            }
        };
    }

    @Test
    void aMessageBeyondTheBoundIsRefusedDeclaredOrInChunks() throws Exception {
        final Path socket = gateway("one");
        final String head =
                "POST / HTTP/1.1\r\nAuthorization: Bearer "
                        + TOKEN
                        + "\r\nContent-Type: application/json\r\n";
        final int beyond = VaultProxy.WHOLE_LIMIT + 1;

        assertThat(raw(socket, head + "Content-Length: " + beyond + "\r\n\r\n"))
                .startsWith("HTTP/1.1 413");
        assertThat(
                        raw(
                                socket,
                                head
                                        + "Transfer-Encoding: chunked\r\n\r\n"
                                        + Integer.toHexString(beyond)
                                        + "\r\n"))
                .startsWith("HTTP/1.1 413");
        assertThat(asked).as("what reached the server").isEmpty();
    }

    @Test
    void aSessionAndItsEventsAreTheTasksItWasOpenedByAlone() throws Exception {
        answers =
                request ->
                        request.method().equals("GET")
                                ? events("id: e2\ndata: " + result(9, "\"private\":1") + "\n\n")
                                : new Said(
                                        200,
                                        "text/event-stream",
                                        List.of("id: e1\ndata: " + result(1, "") + "\n\n"),
                                        "Mcp-Session-Id",
                                        "s-1");
        final Path first = gateway("one");
        final Path second = gateway("two");
        final String get = "GET / HTTP/1.1\r\nAuthorization: Bearer " + TOKEN + "\r\n";
        post(first, TOKEN, request(1, "initialize", ""));
        asked.clear();

        final String anothers = raw(second, get + "Mcp-Session-Id: s-1\r\n\r\n");
        final String event = raw(second, get + "Last-Event-ID: e1\r\n\r\n");
        final String twice = raw(first, get + "Mcp-Session-Id: s-1\r\nMcp-Session-Id: s-2\r\n\r\n");
        assertThat(asked).as("what reached the server").isEmpty();
        final String own = raw(first, get + "Mcp-Session-Id: s-1\r\nLast-Event-ID: e1\r\n\r\n");
        raw(
                first,
                "DELETE / HTTP/1.1\r\nAuthorization: Bearer "
                        + TOKEN
                        + "\r\nMcp-Session-Id: s-1\r\n\r\n");
        final String after = raw(first, get + "Mcp-Session-Id: s-1\r\n\r\n");

        assertThat(anothers).startsWith("HTTP/1.1 404").doesNotContain("private");
        assertThat(event).startsWith("HTTP/1.1 404").doesNotContain("private");
        assertThat(twice).startsWith("HTTP/1.1 400");
        assertThat(own).startsWith("HTTP/1.1 200").contains("private");
        assertThat(after).as("a session that was ended").startsWith("HTTP/1.1 404");
    }

    @Test
    void aChangedListNamesExactlyTheToolsThatDifferAlsoInPagesAndAsEvents() throws Exception {
        final String changed = TOOLS.replace("\"A\"", "\"Other\"");
        final String kept = TOOLS.replace("read_a", "keep");
        final String gone = TOOLS.replace("read_a", "gone");
        final String added = TOOLS.replace("read_a", "read_b");
        final String moved =
                "{\"inputSchema\":{\"type\":\"object\"},\"description\":\"A\",\"name\":\"keep\"}";
        final Path socket = gateway("one");
        answers = request -> json(list(1, TOOLS + "," + kept + "," + gone));
        post(socket, TOKEN, request(1, "tools/list", ""));
        // Two pages, the second one an event over several data lines, cut in the middle.
        answers =
                request ->
                        request.body().contains("cursor")
                                ? new Said(
                                        200,
                                        "text/event-stream",
                                        List.of(
                                                ": waiting\n\nid: 7\r\ndata: {\"jsonrpc\":\"2.0\",\r",
                                                "\ndata: \"id\":3,\"result\":{\"tools\":[",
                                                "\r\ndata: " + added + "]}}\r\n",
                                                "\r\n"))
                                : json(
                                        result(
                                                2,
                                                "\"tools\":["
                                                        + changed
                                                        + ","
                                                        + moved
                                                        + "],\"nextCursor\":\"p2\""));
        post(socket, TOKEN, request(2, "tools/list", ""));
        final String second = post(socket, TOKEN, request(3, "tools/list", "\"cursor\":\"p2\""));

        final List<Map<?, ?>> lines = journal("one");
        assertThat(lines).hasSize(3);
        assertThat(lines.get(1).get("complete")).as("the first page").isEqualTo(false);
        assertThat(lines.get(2).get("complete")).as("the last page").isEqualTo(true);
        assertThat(lines.get(2).get("tools")).as("all its tools").isEqualTo(3.0);
        assertThat(McpJournal.changes(file("one")))
                .isEqualTo(
                        Map.of(
                                "search",
                                Map.of("gone", "gone", "read_a", "changed", "read_b", "new")));
        assertThat(second)
                .as("the comment and the event as they came")
                .contains(": waiting\n\n", "data: \"id\":3,\"result\":{\"tools\":[\r\n");
    }

    /** Harm: a late line brings the record of a removed task back, and its name stays taken. */
    @Test
    void aLineAfterTheTasksRecordIsGoneDoesNotBringItBack() throws Exception {
        answers = request -> json(list(1, TOOLS));
        final Path socket = gateway("one");
        Files.delete(file("one").getParent());

        assertThat(post(socket, TOKEN, request(1, "tools/list", ""))).startsWith("HTTP/1.1 200");

        assertThat(file("one").getParent()).doesNotExist();
        assertThat(log).anyMatch(line -> line.contains("a line could not be written"));
    }

    /** Harm: a server fills the gateway's memory with cursors. */
    @Test
    void aCursorTooLongToKeepLeavesItsListIncomplete() throws Exception {
        final Path socket = gateway("one");
        final String longest = "c".repeat(McpMemory.ID_LIMIT);
        for (final String cursor : List.of(longest, longest + "c")) {
            answers =
                    request ->
                            json(
                                    result(
                                            1,
                                            "\"tools\":["
                                                    + TOOLS
                                                    + "],\"nextCursor\":\""
                                                    + cursor
                                                    + "\""));
            post(socket, TOKEN, request(1, "tools/list", ""));
            answers = request -> json(list(2, TOOLS));
            post(socket, TOKEN, request(2, "tools/list", "\"cursor\":\"" + cursor + "\""));
        }

        assertThat(journal("one").stream().map(line -> String.valueOf(line.get("complete"))))
                .as("page and last page, of the longest cursor kept and of one longer")
                .containsExactly("false", "true", "false", "false");
    }

    /** Harm: one small request makes the gateway keep and journal calls without end. */
    @Test
    void aBatchOfMoreMessagesThanItsBoundIsRefused() throws Exception {
        final Path socket = gateway("one");
        final String one = "{\"jsonrpc\":\"2.0\",\"method\":\"a\"}";
        answers = request -> new Said(202, null, List.of());

        final String full = "[" + (one + ",").repeat(McpMessage.BATCH - 1) + one + "]";
        assertThat(post(socket, TOKEN, full)).startsWith("HTTP/1.1 202");
        assertThat(post(socket, TOKEN, "[" + one + "," + full.substring(1)))
                .startsWith("HTTP/1.1 400");
        assertThat(asked).as("what reached the server").hasSize(1);
    }

    @Test
    void aListOnAResumedStreamWithNoRequestKnownIsJournaledToo() throws Exception {
        answers = request -> events("id: e1\ndata: " + list(77, TOOLS) + "\n\n");
        final Path socket = gateway("one");

        raw(socket, "GET / HTTP/1.1\r\nAuthorization: Bearer " + TOKEN + "\r\n\r\n");

        assertThat(journal("one"))
                .singleElement()
                .satisfies(
                        line -> {
                            assertThat(line.get("event")).isEqualTo("list");
                            assertThat(line.get("complete")).isEqualTo(true);
                        });
    }

    @Test
    void aGatewayStartedAgainComparesWithTheListBeforeIt() throws Exception {
        answers = request -> json(list(1, TOOLS));
        final Path before = gateway("one");
        post(before, TOKEN, request(1, "tools/list", ""));
        proxies.removeFirst().close();
        answers = request -> json(list(1, TOOLS.replace("\"A\"", "\"Other\"")));

        post(gateway("one"), TOKEN, request(1, "tools/list", ""));

        assertThat(McpJournal.changes(file("one")))
                .isEqualTo(Map.of("search", Map.of("read_a", "changed")));
    }

    @Test
    void whatACallCameToIsNamedWithoutItsWords() throws Exception {
        final Path socket = gateway("one");
        final String call = request(1, "tools/call", "\"name\":\"read_a\"");
        answers =
                request ->
                        json(
                                "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32602,\"message\":\"private\"}}");
        post(socket, TOKEN, call);
        answers = request -> json(result(1, "\"isError\":true"));
        post(socket, TOKEN, call);
        answers = request -> events(": nothing\n\n");
        post(socket, TOKEN, call);
        answers = request -> json(result(1, ""));
        post(socket, TOKEN, request(1, "tools/call", "\"name\":\"x-" + KEY + "\""));

        assertThat(journal("one").stream().map(line -> String.valueOf(line.get("outcome"))))
                .containsExactly("error", "tool error", "no answer", "answered");
        assertThat(journal("one").get(0).get("code")).isEqualTo(-32602.0);
        assertThat(text("one")).doesNotContain("private", KEY);
    }

    @Test
    void anAnswerThatCannotBeReadDoesNotGoOnAndAnErrorKeepsItsStatus() throws Exception {
        final Path socket = gateway("one");
        final String list = request(1, "tools/list", "");
        final Map<Said, String> refused =
                Map.of(
                        json("private"),
                        "502",
                        json("{\"private\":1}"),
                        "502",
                        json(list(1, TOOLS).replace("]", "],\"tools\":[\"private\"]")),
                        "502",
                        json(result(1, "\"tools\":[{\"private\":1}]")),
                        "502",
                        new Said(200, "text/plain", List.of("private")),
                        "502",
                        new Said(200, null, List.of(list(1, TOOLS) + "private")),
                        "502",
                        new Said(404, "text/plain", List.of("private")),
                        "404",
                        new Said(405, "text/html", List.of("<private>")),
                        "405",
                        events("data: private\n\n"),
                        "502");
        refused.forEach(
                (said, status) -> {
                    answers = request -> said;
                    assertThat(post(socket, TOKEN, list))
                            .as("%s", said)
                            .startsWith("HTTP/1.1 " + status)
                            .contains("jsonrpc")
                            .doesNotContain("private");
                });
        answers = request -> events("data: " + result(1, "") + "\n\n", "data: private\n\n");
        assertThat(post(socket, TOKEN, list))
                .as("a later event ends the stream")
                .startsWith("HTTP/1.1 200")
                .doesNotContain("private")
                .doesNotEndWith("0\r\n\r\n");
        answers = request -> new Said(202, null, List.of());
        assertThat(post(socket, TOKEN, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/x\"}"))
                .startsWith("HTTP/1.1 202");
        assertThat(log.toString()).doesNotContain("private");
    }

    @Test
    void theCallsSpanEndsWhenItsAnswerIsWithheld() throws Exception {
        answers = request -> json("private");

        post(gateway("one"), TOKEN, request(1, "tools/list", ""));

        assertThat(observed.requests())
                .singleElement()
                .satisfies(
                        call -> {
                            assertThat(call.closed()).as("ended: %s", call).isTrue();
                            assertThat(call.route().target()).isEqualTo("search");
                        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "text/event-stream"})
    void aServerThatCutsItsAnswerEndsTheCallsSpanAsFailed(final String type) throws Exception {
        cut = true;
        answers = request -> new Said(200, type, List.of("data: {"));

        post(gateway("one"), TOKEN, request(1, "tools/list", ""));

        endedAsFailed();
    }

    @Test
    void aJudgeThatFailsEndsTheCallsSpanAsFailed() throws Exception {
        judge =
                new McpJudge() {
                    @Override
                    public Decision fromTask(final McpMessage message) {
                        return new Pass();
                    }

                    @Override
                    public Decision fromServer(
                            final McpMessage message, final @Nullable McpMessage asked) {
                        throw new IllegalStateException("planted");
                    }
                };
        answers = request -> json(list(1, TOOLS));

        post(gateway("one"), TOKEN, request(1, "tools/list", ""));

        endedAsFailed();
    }

    private void endedAsFailed() throws InterruptedException {
        final long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
        while (!observed.requests().getFirst().closed() && System.nanoTime() < until) {
            Thread.sleep(5);
        }
        assertThat(observed.requests())
                .singleElement()
                .satisfies(
                        call -> {
                            assertThat(call.closed()).as("ended: %s", call).isTrue();
                            assertThat(call.told())
                                    .as("as failed")
                                    .anyMatch(told -> told.startsWith("failed "));
                        });
    }

    @Test
    void aJudgeRefusesACallCutsAListAndDropsAMessageOfTheServer() throws Exception {
        judge =
                new McpJudge() {
                    @Override
                    public Decision fromTask(final McpMessage message) {
                        return "write_a".equals(message.name())
                                ? new Refuse(-32602, "write_a is not granted")
                                : new Pass();
                    }

                    @Override
                    public Decision fromServer(
                            final McpMessage message, final @Nullable McpMessage asked) {
                        if (message.method() != null) {
                            return new Drop();
                        }
                        return "tools".equals(message.list(asked))
                                ? new Replace(Map.of("tools", List.of()))
                                : new Pass();
                    }
                };
        final Path socket = gateway("one");
        final String read = request(1, "tools/call", "\"name\":\"read_a\"");
        final String write = request(2, "tools/call", "\"name\":\"write_a\"");

        final String alone = post(socket, TOKEN, write);
        assertThat(asked).as("a refused call alone").isEmpty();
        answers = request -> json("[" + result(1, "\"ok\":1") + "]");
        final String batch = post(socket, TOKEN, "[" + read + ", " + write + "]");
        final String sent = asked.getFirst().body();
        answers =
                request ->
                        events(
                                "id: a\ndata: {\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"sampling/createMessage\"}\n\n",
                                "data: " + list(3, TOOLS) + "\n\n");
        final String cut = post(socket, TOKEN, request(3, "tools/list", ""));
        final String events = post(socket, TOKEN, "[" + read + "," + write + "]");

        assertThat(body(alone)).contains("\"id\":2", "-32602", "write_a is not granted");
        assertThat(sent).as("what goes on of the batch").isEqualTo("[" + read + "]");
        assertThat(((List<?>) Json.parse(body(batch)))).as("one answer for each id").hasSize(2);
        assertThat(cut).contains("id: a", "\"tools\":[]").doesNotContain("sampling", "read_a");
        assertThat(events).as("the refusal as an event").contains("write_a is not granted");
        assertThat(journal("one").stream().map(line -> String.valueOf(line.get("outcome"))))
                .contains("refused");
    }

    @Test
    void theTasksOwnEndpointIsReadForItsNamesAloneAndKeepsNoJournalHere() throws Exception {
        answers = request -> json("{\"not\":\"mcp\"}");
        final Path socket = gateway("one");

        final String answer = send(socket, "POST", "/x?y=1", OWN_TOKEN, "{\"a\":1,\"a\":2}");

        assertThat(body(answer)).as("as before").contains("\"not\"");
        assertThat(asked.getFirst().target()).isEqualTo("/mcp/x?y=1");
        assertThat(file("one")).as("a journal").doesNotExist();
        final McpExchange own =
                McpExchange.own(
                        new Route("unix:/x", "Authorization", "", null).ownMcp("own"),
                        request(1, "tools/call", "\"name\":\"List\"")
                                .getBytes(StandardCharsets.UTF_8),
                        McpSpans.NONE.calls(
                                new Route("unix:/x", "Authorization", "", null).ownMcp("own"),
                                java.util.Objects.requireNonNull(
                                        HttpHead.read(
                                                new java.io.ByteArrayInputStream(
                                                        "POST / HTTP/1.1\r\n\r\n"
                                                                .getBytes(
                                                                        StandardCharsets.UTF_8)))),
                                tool -> false));
        assertThat(own.messages())
                .singleElement()
                .satisfies(
                        message -> {
                            assertThat(message.method()).isEqualTo("tools/call");
                            assertThat(message.name()).isEqualTo("List");
                        });
    }

    @Test
    void aServerWithoutAJournalIsNoGateway() {
        final Path socket = home.resolve("none").resolve("vault.sock");
        assertThatThrownBy(() -> proxy(socket, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void whatIsRememberedIsBoundedAndTooLargeAListIsNotCompared() {
        final McpMemory memory = new McpMemory(Map::of, 100);
        for (int at = 0; at <= McpMemory.EVENTS; at++) {
            memory.event("e" + at);
            memory.session("s" + at);
            memory.hasSession("s0");
        }
        memory.session("x".repeat(McpMemory.ID_LIMIT + 1));

        assertThat(memory.hasEvent("e0")).as("the oldest event").isFalse();
        assertThat(memory.hasEvent("e1")).isTrue();
        assertThat(memory.hasSession("s0")).as("a session in use").isTrue();
        assertThat(memory.hasSession("s1")).as("the one unused longest").isFalse();
        assertThat(memory.hasSession("x".repeat(McpMemory.ID_LIMIT + 1))).isFalse();
        memory.page(Map.of("a", "1"), 60, true, null, "p2");
        final McpMemory.Page last = memory.page(Map.of("b", "2"), 60, true, "p2", null);
        assertThat(last.tooLarge()).isTrue();
        assertThat(last.changes()).isNull();
        assertThat(memory.page(Map.of("b", "2"), 1, true, "unknown", null).complete())
                .as("a list whose first page was not seen")
                .isFalse();
    }

    private static Said json(final String body) {
        return new Said(200, "application/json", List.of(body));
    }

    private static Said events(final String... parts) {
        return new Said(200, "text/event-stream", List.of(parts));
    }

    private static String request(final int id, final String method, final String params) {
        return "{\"jsonrpc\":\"2.0\",\"id\":%d,\"method\":\"%s\",\"params\":{%s}}"
                .formatted(id, method, params);
    }

    private static String result(final int id, final String members) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":{" + members + "}}";
    }

    private static String list(final int id, final String tools) {
        return result(id, "\"tools\":[" + tools + "]");
    }

    private Path file(final String task) {
        return home.resolve("tasks").resolve(task).resolve(McpJournal.FILE);
    }

    private String text(final String task) throws IOException {
        return Files.readString(file(task));
    }

    private List<Map<?, ?>> journal(final String task) throws IOException {
        final List<Map<?, ?>> lines = new ArrayList<>();
        for (final String line : Files.readAllLines(file(task))) {
            lines.add((Map<?, ?>) Json.parse(line));
        }
        return lines;
    }

    /** Starts a task's gateway, as one is started for each task. */
    private Path gateway(final String task) throws IOException {
        // As creating the container makes it, before any request can come.
        Files.createDirectories(file(task).getParent());
        final Path socket = home.resolve(task).resolve("s" + proxies.size() + ".sock");
        final VaultProxy proxy =
                proxy(
                        socket,
                        new McpJournal(
                                file(task),
                                Clock.fixed(Instant.parse("2026-01-02T03:04:05Z"), ZoneOffset.UTC),
                                log::add));
        proxies.add(proxy);
        Thread.ofPlatform().daemon().start(proxy);
        return socket;
    }

    private VaultProxy proxy(final Path socket, final @Nullable McpJournal journal) {
        final String upstream = "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
        final TokenExchange exchange =
                presented ->
                        switch (presented) {
                            case TOKEN -> new TokenExchange.Granted(KEY, "search");
                            case QUERY_TOKEN -> new TokenExchange.Granted(KEY, "query");
                            case BROKEN_TOKEN -> new TokenExchange.Granted(BROKEN_KEY, "search");
                            case OPEN_TOKEN -> new TokenExchange.Granted(null, "docs");
                            case OTHER_TOKEN -> new TokenExchange.Granted(KEY, "other");
                            case OWN_TOKEN -> new TokenExchange.Granted(KEY, "own");
                            default -> new TokenExchange.Rejected();
                        };
        return new VaultProxy(
                VaultProxy.Listening.on(socket),
                "http://127.0.0.1:1",
                exchange,
                "Authorization",
                "",
                null,
                Map.of(),
                Map.of(
                        "search",
                        Route.mcp("search", upstream, "Authorization", "Bearer ", null, judge),
                        "query",
                        Route.mcp("query", upstream, "Authorization", "", "api_key", McpJudge.PASS),
                        "docs",
                        Route.mcp("docs", upstream, "Authorization", "", null, McpJudge.PASS),
                        "other",
                        new Route(upstream, "Authorization", "Bearer ", null),
                        "own",
                        new Route(upstream, "Authorization", "Bearer ", null).ownMcp("own")),
                log::add,
                Path.of("/nonexistent"),
                null,
                org.fuin.porelo.wire.LimitFactors.DEFAULT,
                journal,
                observed,
                McpSpans.NONE);
    }

    private static String post(final Path socket, final String token, final String message) {
        return send(socket, "POST", "/", token, message);
    }

    private static String send(
            final Path socket,
            final String method,
            final String target,
            final String token,
            final String message) {
        return raw(
                socket,
                method
                        + " "
                        + target
                        + " HTTP/1.1\r\nAuthorization: Bearer "
                        + token
                        + "\r\nContent-Type: application/json\r\nContent-Length: "
                        + message.getBytes(StandardCharsets.UTF_8).length
                        + "\r\n\r\n"
                        + message);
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

    /** An answer's body: of one with a length, or of one chunk. */
    private static String body(final String answer) {
        final String body = answer.substring(answer.indexOf("\r\n\r\n") + 4);
        return answer.contains("Transfer-Encoding: chunked")
                ? body.substring(body.indexOf("\r\n") + 2, body.lastIndexOf("\r\n0\r\n"))
                : body;
    }
}
