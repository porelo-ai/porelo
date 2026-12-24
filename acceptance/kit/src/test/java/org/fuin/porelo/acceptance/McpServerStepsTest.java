package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * The stand-in MCP servers, started here by the published steps alone and asked as a client asks
 * them. Harm: a stand-in that takes a request without its key, or leaves one out of its log, lets
 * every scenario about the gateway pass.
 */
@Timeout(120)
class McpServerStepsTest {

    private static final String OLDER = "2025-11-25";

    private static final String NEWER = "2026-07-28";

    @TempDir Path home;

    private McpServerSteps steps;

    @BeforeEach
    void prepare() {
        steps = new McpServerSteps(new LocalScript(home));
    }

    @AfterEach
    void stop() throws IOException {
        steps.stop();
    }

    @Test
    void theOlderRevisionListsAndCallsInASessionWithItsKeyAlone() throws Exception {
        steps.aServer("search", OLDER, "read_a, write_a");

        final HttpResponse<String> keyless = post("search", "", request(1, "initialize", ""));
        final String key = "Bearer " + Files.readString(file("search.key")).strip();
        final HttpResponse<String> opened = post("search", key, request(1, "initialize", ""));
        final String session = opened.headers().firstValue("Mcp-Session-Id").orElseThrow();
        final HttpResponse<String> listed =
                post("search", key, request(2, "tools/list", ""), "Mcp-Session-Id", session);
        final HttpResponse<String> called =
                post(
                        "search",
                        key,
                        request(
                                3,
                                "tools/call",
                                "\"name\":\"read_a\",\"arguments\":{\"q\":\"private\"}"),
                        "Mcp-Session-Id",
                        session);
        final HttpResponse<String> anothers =
                post("search", key, request(4, "tools/list", ""), "Mcp-Session-Id", "another");

        assertThat(keyless.statusCode()).as("a request without the key").isEqualTo(401);
        assertThat(names(result(listed.body())))
                .as("its tools")
                .containsExactly("read_a", "write_a");
        assertThat(called.body()).as("the call's answer").contains("ran read_a");
        assertThat(anothers.statusCode()).as("a session it did not open").isEqualTo(404);
        steps.received("search", "tools/call read_a", 1);
        steps.received("search", "tools/call", 1);
        steps.received("search", "tools/call write_a", 0);
        assertThatThrownBy(() -> steps.carriedItsKey("search"))
                .as("the request without the key is in the log")
                .isInstanceOf(AssertionError.class);
        assertThat(Files.readString(work().resolve("requests.jsonl")))
                .as("the log holds no argument, key or session")
                .doesNotContain("private", key.substring(7), session);
    }

    @Test
    void theNewerRevisionNeedsNoSessionAndHeadersThatSayWhatTheBodySays() throws Exception {
        steps.aServerWithoutAKey("docs", NEWER, "read_a");
        final String meta =
                "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"" + NEWER + "\"}";

        final HttpResponse<String> listed =
                post(
                        "docs",
                        "",
                        request(1, "tools/list", meta),
                        "MCP-Protocol-Version",
                        NEWER,
                        "Mcp-Method",
                        "tools/list");
        final HttpResponse<String> other =
                post(
                        "docs",
                        "",
                        request(2, "tools/call", "\"name\":\"read_a\"," + meta),
                        "MCP-Protocol-Version",
                        NEWER,
                        "Mcp-Method",
                        "tools/call",
                        "Mcp-Name",
                        "write_a");

        assertThat(names(result(listed.body()))).as("its tools").containsExactly("read_a");
        assertThat(other.statusCode()).as("a header naming another tool").isEqualTo(400);
        steps.carriedNoKey("docs");
    }

    @Test
    void aChangedListComesInPagesAndAsEventsAndAResumedStreamRepeatsIt() throws Exception {
        steps.aServerWithoutAKey("search", OLDER, "read_a");
        steps.offers(
                "search",
                """
                [{"name": "read_a", "description": "Other", "inputSchema": {"type": "object"}},
                 {"name": "read_b", "description": "New", "inputSchema": {"type": "object"}}]
                """);
        steps.inPages("search", 1);
        steps.withEvents("search");

        final HttpResponse<String> opened = post("search", "", request(1, "initialize", ""));
        final String session = opened.headers().firstValue("Mcp-Session-Id").orElseThrow();
        final String before = opened.body().lines().findFirst().orElseThrow().substring(4);
        final String first =
                post("search", "", request(2, "tools/list", ""), "Mcp-Session-Id", session).body();
        final String second =
                post(
                                "search",
                                "",
                                request(3, "tools/list", "\"cursor\":\"1\""),
                                "Mcp-Session-Id",
                                session)
                        .body();
        final HttpResponse<String> resumed =
                client().send(
                                builder(
                                                "search",
                                                "",
                                                "Mcp-Session-Id",
                                                session,
                                                "Last-Event-ID",
                                                before)
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());

        assertThat(first.lines().filter(line -> line.startsWith("data:")).count())
                .as("one message over several data lines")
                .isGreaterThan(1);
        assertThat(names(result(data(first)))).as("the first page").containsExactly("read_a");
        assertThat(result(data(first))).as("more to come").containsEntry("nextCursor", "1");
        assertThat(names(result(data(second)))).as("the second page").containsExactly("read_b");
        assertThat(resumed.body()).as("what came after the first event").isEqualTo(first + second);
    }

    @Test
    void anotherAddressIsSeenAndStoppingLeavesNothing() throws Exception {
        final Path authorities = home.resolve("config/porelo/ca-certificates.pem");
        steps.aServerWithoutAKey("search", OLDER, "read_a");
        steps.noOtherAddress();
        assertThat(authorities).as("the authority the account trusts meanwhile").exists();
        client().send(
                        HttpRequest.newBuilder(URI.create(url("search") + "?x=1")).GET().build(),
                        HttpResponse.BodyHandlers.discarding());

        assertThatThrownBy(steps::noOtherAddress)
                .as("a request with a query is at no server's address")
                .isInstanceOf(AssertionError.class);
        steps.stop();

        assertThat(work()).as("its files").doesNotExist();
        assertThat(authorities).as("the file only it had written to").doesNotExist();
    }

    private Path work() {
        return home.resolve("porelo-stub-mcp-server");
    }

    private Path file(final String name) {
        return work().resolve("servers").resolve(name);
    }

    private String url(final String server) throws IOException {
        return Files.readString(file(server + ".url")).strip();
    }

    private static String request(final int id, final String method, final String params) {
        return "{\"jsonrpc\":\"2.0\",\"id\":%d,\"method\":\"%s\",\"params\":{%s}}"
                .formatted(id, method, params);
    }

    private HttpResponse<String> post(
            final String server, final String key, final String body, final String... headers)
            throws Exception {
        return client().send(
                        builder(server, key, headers)
                                .POST(HttpRequest.BodyPublishers.ofString(body))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder builder(
            final String server, final String key, final String... headers) throws IOException {
        final HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(server)));
        if (!key.isEmpty()) {
            builder.header("Authorization", key);
        }
        return headers.length == 0 ? builder : builder.headers(headers);
    }

    /** A client that trusts what the account's file adds, as Porelo does. */
    private HttpClient client() throws Exception {
        final KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null, null);
        try (var in = Files.newInputStream(home.resolve("config/porelo/ca-certificates.pem"))) {
            for (final Certificate each :
                    CertificateFactory.getInstance("X.509").generateCertificates(in)) {
                store.setCertificateEntry("added", each);
            }
        }
        final TrustManagerFactory trust =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        final SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, trust.getTrustManagers(), null);
        return HttpClient.newBuilder().sslContext(context).build();
    }

    private static String data(final String event) {
        return event.lines()
                .filter(line -> line.startsWith("data: "))
                .map(line -> line.substring(6))
                .collect(Collectors.joining("\n"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> result(final String body) {
        return (Map<String, Object>) ((Map<?, ?>) Json.parse(body)).get("result");
    }

    private static List<String> names(final Map<String, Object> result) {
        return ((List<?>) result.get("tools"))
                .stream().map(tool -> String.valueOf(((Map<?, ?>) tool).get("name"))).toList();
    }
}
