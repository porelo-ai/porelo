package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.forge.http.Route;
import org.fuin.porelo.testing.Recorded;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link PassedOn} through both brokers: what a trace is told of a request a task sends.
 * Harm: a trace leaves the machine, so whatever a task wrote into its method, path or headers, and
 * the key the gateway adds, would leave with it.
 */
class PassedOnTest {

    /** The token first in a repository's address. */
    private static final org.fuin.porelo.vault.PhantomToken OWN =
            org.fuin.porelo.vault.PhantomToken.mint(
                    "example", "repositories", java.time.Instant.MAX);

    private static final String EVENT = "data: {\"n\":1}\n\n";

    private static final String TASKS_TRACE =
            "Traceparent: 00-0123456789abcdef0123456789abcdef-0123456789abcdef-01\r\n"
                    + "Tracestate: planted=marker-value\r\n"
                    + "Baggage: planted=marker-value\r\n";

    /** A read of a package repository. */
    private static final String READ =
            "GET /" + OWN.value() + "/corp/planted-segment HTTP/1.1\r\n\r\n";

    private final Recorded recorded = new Recorded();

    private java.util.function.Consumer<String> log = line -> {};

    @Test
    void aRequestOfACredentialWithoutAProviderIsToldByAFixedWordAndNothingTheTaskWrote(
            @TempDir Path dir) throws Exception {
        try (Destination provider = Destination.tcp(Destination.json("{}"));
                VaultProxy proxy = vault(dir, provider.address(), Map.of(), recorded)) {
            Destination.send(proxy.port(), request("POST", "model-token"));

            toldOnly(new Route("credential", "POST", "/{path}"), "127.0.0.1");
            carriesTheGatewaysTraceAlone(provider);
        }
    }

    @Test
    void aRequestIsToldByItsProviderAndNeverByItsCredentialsName(@TempDir Path dir)
            throws Exception {
        try (Destination forge = Destination.tcp(Destination.json("{}"));
                VaultProxy proxy =
                        vault(
                                dir,
                                "https://provider.invalid",
                                Map.of(
                                        "planted-entry",
                                        new VaultProxy.Route(
                                                forge.address(),
                                                "Authorization",
                                                "Bearer ",
                                                null,
                                                Map.of(),
                                                "provider-a")),
                                recorded)) {
            Destination.send(proxy.port(), request("GET", "planted-entry-token"));

            toldOnly(new Route("provider-a", "GET", "/{path}"), "127.0.0.1");
            carriesTheGatewaysTraceAlone(forge);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Content-Length: 2\r\n\r\n{}",
                "Transfer-Encoding: chunked\r\n\r\n2\r\n{}\r\n0\r\n\r\n"
            })
    void anMcpRequestOverASocketIsToldWithoutAnAddress(String rest, @TempDir Path dir)
            throws Exception {
        try (Destination mcp = Destination.unix(dir, Destination.json("{\"ok\":1}"));
                VaultProxy proxy =
                        vault(
                                dir,
                                "https://provider.invalid",
                                Map.of("mcp", route(mcp.address()).ownMcp("mcp")),
                                recorded)) {
            Destination.send(
                    proxy.port(),
                    "POST /planted-segment HTTP/1.1\r\nX-Api-Key: mcp-token\r\n"
                            + TASKS_TRACE
                            + rest);

            toldOnly(new Route("mcp", "POST", "/{path}"), "mcp");
            assertThat(recorded.requests().getFirst().port()).as("no port").isEqualTo(-1);
            assertThat(recorded.requests().getFirst().told())
                    .as("both bodies counted, and nothing failed")
                    .contains("answered 200", "sent 2", "ended 8")
                    .noneMatch(told -> told.startsWith("failed"));
            carriesTheGatewaysTraceAlone(mcp);
        }
    }

    @Test
    void aRepositoryRequestIsToldByTheRepositorysName(@TempDir Path dir) throws Exception {
        try (Destination repository = Destination.tcp(Destination.json("{}"));
                RepositoryProxy proxy = repositories(dir, repository.address())) {
            Destination.send(
                    proxy.port(),
                    "GET /"
                            + OWN.value()
                            + "/corp/planted-segment?planted=marker-query HTTP/1.1\r\n"
                            + TASKS_TRACE
                            + "\r\n");

            toldOnly(new Route("corp", "GET", "/{path}"), "127.0.0.1");
            carriesTheGatewaysTraceAlone(repository);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"PLANTEDMETHOD", "planted-method_1", "post"})
    void aMethodHttpDoesNotHaveIsNeverTold(String method, @TempDir Path dir) throws Exception {
        try (Destination provider = Destination.tcp(Destination.json("{}"));
                VaultProxy proxy = vault(dir, provider.address(), Map.of(), recorded)) {
            Destination.send(proxy.port(), request(method, "model-token"));

            toldOnly(new Route("credential", "OTHER", "/{path}"), "127.0.0.1");
            assertThat(recorded.requests().toString()).doesNotContain(method);
            assertThat(provider.heads().getFirst().method())
                    .as("the destination still gets the task's own method")
                    .isEqualTo(method);
        }
    }

    @Test
    void anEventStreamIsOneRequestUntilItsLastEvent(@TempDir Path dir) throws Exception {
        final CountDownLatch goOn = new CountDownLatch(1);
        try (Destination provider = Destination.tcp(events(goOn));
                VaultProxy proxy = vault(dir, provider.address(), Map.of(), recorded);
                SocketChannel task = connected(proxy.port())) {
            final InputStream answer = Channels.newInputStream(task);
            readUntil(answer, EVENT);

            assertThat(recorded.requests())
                    .as("one request, still open while events come")
                    .singleElement()
                    .satisfies(
                            request -> {
                                assertThat(request.told()).contains("answered 200");
                                assertThat(request.told())
                                        .noneMatch(told -> told.startsWith("ended"));
                                assertThat(request.closed()).isFalse();
                            });
            goOn.countDown();
            answer.readAllBytes();

            awaited("closed", () -> recorded.requests().getFirst().closed());
            assertThat(recorded.requests())
                    .as("one request for the whole stream, counted to its end")
                    .singleElement()
                    .satisfies(
                            request ->
                                    assertThat(request.told())
                                            .endsWith("ended " + 2 * EVENT.length(), "close"));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aTaskThatGoesAwayEndsItsRequestAsFailed(boolean socket, @TempDir Path dir)
            throws Exception {
        final Destination.Answer endless =
                out -> {
                    startEvents(out);
                    while (true) {
                        event(out);
                        Thread.sleep(5);
                    }
                };
        try (Destination provider =
                        socket ? Destination.unix(dir, endless) : Destination.tcp(endless);
                VaultProxy proxy = vault(dir, provider.address(), Map.of(), recorded)) {
            try (SocketChannel task = connected(proxy.port())) {
                readUntil(Channels.newInputStream(task), EVENT);
            }

            awaited("closed", () -> recorded.requests().getFirst().closed());
            final List<String> told = recorded.requests().getFirst().told();
            assertThat(told).as("once, as failed, after what came").hasSize(5);
            assertThat(told.get(3)).startsWith("failed ");
            assertThat(told.get(4)).isEqualTo("close");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void anAnswerThatIsWithheldEndsItsRequest(boolean socket, @TempDir Path dir) throws Exception {
        final Destination.Answer credential =
                Destination.json("{\"access_token\":\"marker-value\"}");
        try (Destination provider =
                        socket ? Destination.unix(dir, credential) : Destination.tcp(credential);
                VaultProxy proxy = vault(dir, provider.address(), Map.of(), recorded)) {
            final String answer = Destination.send(proxy.port(), request("POST", "model-token"));

            assertThat(answer).as("nothing passed on").startsWith("HTTP/1.1 400");
            awaited("closed", () -> recorded.requests().getFirst().closed());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://127.0.0.1:1", "unix:%s/porelo/mcp/none.sock"})
    void aDestinationNobodyAnswersAtEndsTheRequestAsFailed(String address, @TempDir Path dir)
            throws Exception {
        try (VaultProxy proxy = vault(dir, address.formatted(dir), Map.of(), recorded)) {
            Destination.send(proxy.port(), request("POST", "model-token"));

            assertThat(recorded.requests())
                    .singleElement()
                    .satisfies(
                            request -> {
                                assertThat(request.told())
                                        .anyMatch(told -> told.startsWith("failed "));
                                assertThat(request.closed()).as("closed").isTrue();
                            });
        }
    }

    @Test
    void aRedirectIsPassedOnAndNeverFollowed(@TempDir Path dir) throws Exception {
        try (Destination elsewhere = Destination.tcp(Destination.json("{}"));
                Destination provider =
                        Destination.tcp(
                                out ->
                                        out.write(
                                                ("HTTP/1.1 302 Found\r\nLocation: "
                                                                + elsewhere.address()
                                                                + "/\r\nContent-Length: 0\r\n\r\n")
                                                        .getBytes(StandardCharsets.UTF_8)));
                VaultProxy proxy = vault(dir, provider.address(), Map.of(), recorded)) {
            final String answer = Destination.send(proxy.port(), request("GET", "model-token"));

            assertThat(answer).as("the redirect itself").startsWith("HTTP/1.1 302");
            assertThat(elsewhere.heads()).as("requests where it points").isEmpty();
            assertThat(recorded.requests()).as("requests told of").hasSize(1);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aTaskThatGoesAwayBeforeTheAnswersHeadEndsTheConnection(
            boolean repositories, @TempDir Path dir) throws Exception {
        final CountDownLatch gone = new CountDownLatch(1);
        final CountDownLatch ended = new CountDownLatch(1);
        final Destination.Answer late =
                out -> {
                    gone.await(30, TimeUnit.SECONDS);
                    try {
                        startEvents(out);
                        while (true) {
                            event(out);
                            Thread.sleep(5);
                        }
                    } catch (IOException ex) {
                        ended.countDown();
                    }
                };
        try (Destination there = Destination.tcp(late);
                AutoCloseable proxy =
                        repositories
                                ? repositories(dir, there.address())
                                : vault(dir, there.address(), Map.of(), recorded)) {
            try (SocketChannel task =
                    repositories
                            ? asking(((RepositoryProxy) proxy).port(), READ)
                            : connected(((VaultProxy) proxy).port())) {
                awaited("asked", () -> !there.heads().isEmpty());
            }
            gone.countDown();

            assertThat(ended.await(10, TimeUnit.SECONDS))
                    .as("the destination sees its connection end")
                    .isTrue();
            awaited("closed", () -> recorded.requests().getFirst().closed());
            assertThat(recorded.requests().getFirst().told())
                    .anyMatch(told -> told.startsWith("failed "));
        }
    }

    @Test
    void aTaskThatLeavesARepositorysAnswerEndsItsRequestAsFailed(@TempDir Path dir)
            throws Exception {
        final Destination.Answer endless =
                out -> {
                    startEvents(out);
                    while (true) {
                        event(out);
                        Thread.sleep(5);
                    }
                };
        try (Destination repository = Destination.tcp(endless);
                RepositoryProxy proxy = repositories(dir, repository.address())) {
            try (SocketChannel task = asking(proxy.port(), READ)) {
                readUntil(Channels.newInputStream(task), "data: ");
            }

            endedAsFailed("IOException");
        }
    }

    @Test
    void anAnswerCutOffForTheCredentialInItIsToldAsFailed(@TempDir Path dir) throws Exception {
        try (Destination repository =
                        Destination.tcp(Destination.json("{\"echo\":\"the-real-key\"}"));
                RepositoryProxy proxy = repositories(dir, repository.address())) {
            assertThat(Destination.send(proxy.port(), READ)).doesNotContain("the-real-key");

            endedAsFailed("CutOff");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void anAnswerBrokenByAFaultOfTheGatewayIsToldAsFailed(boolean repositories, @TempDir Path dir)
            throws Exception {
        log =
                line -> {
                    throw new IllegalStateException("planted");
                };
        try (Destination there = Destination.tcp(Destination.json("{}"));
                AutoCloseable proxy =
                        repositories
                                ? repositories(dir, there.address())
                                : vault(dir, there.address(), Map.of(), recorded)) {
            if (repositories) {
                Destination.send(((RepositoryProxy) proxy).port(), READ);
            } else {
                Destination.send(((VaultProxy) proxy).port(), request("POST", "model-token"));
            }

            endedAsFailed("IllegalStateException");
        }
    }

    @Test
    void aRepositorysRedirectIsTwoRequestsEachEnded(@TempDir Path dir) throws Exception {
        final java.util.concurrent.atomic.AtomicInteger asked =
                new java.util.concurrent.atomic.AtomicInteger();
        try (Destination repository =
                        Destination.tcp(
                                out -> {
                                    if (asked.getAndIncrement() == 0) {
                                        out.write(
                                                ("HTTP/1.1 302 Found\r\nLocation: /repository/there"
                                                                + "\r\nContent-Length: 0\r\n"
                                                                + "Connection: close\r\n\r\n")
                                                        .getBytes(StandardCharsets.UTF_8));
                                    } else {
                                        Destination.json("{}").write(out);
                                    }
                                });
                RepositoryProxy proxy = repositories(dir, repository.address())) {
            assertThat(Destination.send(proxy.port(), READ)).startsWith("HTTP/1.1 200");

            awaited("two told of", () -> recorded.requests().size() == 2);
            for (final Recorded.Request request : recorded.requests()) {
                awaited("closed", request::closed);
                assertThat(request.route()).isEqualTo(new Route("corp", "GET", "/{path}"));
                assertThat(request.toString()).doesNotContain("planted-segment", "there");
            }
            assertThat(recorded.requests().getFirst().told()).contains("answered 302");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void closingTheBrokerEndsTheRequestsStillOpen(boolean socket, @TempDir Path dir)
            throws Exception {
        final CountDownLatch never = new CountDownLatch(1);
        final Destination.Answer waiting =
                out -> {
                    startEvents(out);
                    event(out);
                    never.await(30, TimeUnit.SECONDS);
                };
        try (Destination provider =
                        socket ? Destination.unix(dir, waiting) : Destination.tcp(waiting);
                VaultProxy proxy = vault(dir, provider.address(), Map.of(), recorded);
                SocketChannel task = connected(proxy.port())) {
            readUntil(Channels.newInputStream(task), EVENT);

            proxy.close();

            assertThat(recorded.requests())
                    .as("ended by the time the broker is closed")
                    .singleElement()
                    .satisfies(
                            request -> {
                                assertThat(request.closed()).as("closed").isTrue();
                                assertThat(request.told())
                                        .as("once, as failed: %s", request)
                                        .filteredOn(told -> told.startsWith("failed "))
                                        .hasSize(1);
                            });
        } finally {
            never.countDown();
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://planted.example/mcp",
                "https://planted.example/mcp?key=marker-value",
                "planted.example/mcp",
                "planted?key=marker-value",
                "Planted Customer"
            })
    void anAddressInANamesPlaceIsNeverTold(String name) {
        assertThat(
                        VaultProxy.destination(
                                VaultProxy.Route.mcp(
                                        name, "https://a.invalid", "", "", null, McpJudge.PASS)))
                .isEqualTo("mcp");
        assertThat(
                        RepositoryProxy.destination(
                                new RepositoryProxy.Repository(
                                        name, "https://a.invalid", "", "", List.of())))
                .isEqualTo("repository");
    }

    @Test
    void aServersAndARepositorysOwnNameIsTold() {
        assertThat(
                        VaultProxy.destination(
                                VaultProxy.Route.mcp(
                                        "search",
                                        "https://a.invalid",
                                        "",
                                        "",
                                        null,
                                        McpJudge.PASS)))
                .isEqualTo("search");
        assertThat(
                        RepositoryProxy.destination(
                                new RepositoryProxy.Repository(
                                        "corp", "https://a.invalid", "", "", List.of())))
                .isEqualTo("corp");
    }

    /** Harm: a task that no longer reads keeps the broker's thread, and the request stays open. */
    @Test
    void closingTheRepositoryBrokerEndsTheRequestOfATaskThatNoLongerReads(@TempDir Path dir)
            throws Exception {
        final java.util.concurrent.atomic.AtomicLong events =
                new java.util.concurrent.atomic.AtomicLong();
        try (Destination repository =
                        Destination.tcp(
                                out -> {
                                    startEvents(out);
                                    while (true) {
                                        event(out);
                                        events.incrementAndGet();
                                    }
                                });
                RepositoryProxy proxy = repositories(dir, repository.address());
                SocketChannel task = asking(proxy.port(), READ)) {
            readUntil(Channels.newInputStream(task), "data: ");
            // Every buffer between the two is full once nothing more goes out.
            for (long before = -1; before != events.get(); Thread.sleep(500)) {
                before = events.get();
            }

            proxy.close();

            assertThat(recorded.requests())
                    .as("ended by the time the broker is closed")
                    .singleElement()
                    .satisfies(
                            request -> {
                                assertThat(request.closed()).as("closed").isTrue();
                                assertThat(request.told())
                                        .as("as failed: %s", request)
                                        .anyMatch(told -> told.startsWith("failed "));
                            });
        }
    }

    private void endedAsFailed(String error) throws InterruptedException {
        awaited("closed", () -> recorded.requests().getFirst().closed());
        assertThat(recorded.requests().getFirst().told())
                .as("what was told of the request")
                .contains("failed " + error);
    }

    @Test
    void anObserverOfNothingAddsNoHeader(@TempDir Path dir) throws Exception {
        try (Destination provider = Destination.tcp(Destination.json("{}"));
                VaultProxy proxy = vault(dir, provider.address(), Map.of(), HttpObserver.NONE)) {
            Destination.send(proxy.port(), request("POST", "model-token"));

            assertThat(provider.heads().getFirst().value("traceparent")).isNull();
        }
    }

    private void toldOnly(Route route, String host) throws InterruptedException {
        awaited("told of", () -> !recorded.requests().isEmpty());
        awaited("closed", () -> recorded.requests().getFirst().closed());
        assertThat(recorded.requests())
                .as("the one request, by its route")
                .singleElement()
                .satisfies(
                        request -> {
                            assertThat(request.route()).isEqualTo(route);
                            assertThat(request.host()).isEqualTo(host);
                            assertThat(request.toString())
                                    .as("nothing the task wrote, no token and no key")
                                    .doesNotContain(
                                            "planted-segment",
                                            "planted-entry",
                                            "marker-query",
                                            "marker-value",
                                            "-token",
                                            "the-real-key");
                        });
    }

    private static void carriesTheGatewaysTraceAlone(Destination destination) {
        final HttpHead head = destination.heads().getFirst();
        assertThat(head.names().stream().filter("traceparent"::equalsIgnoreCase))
                .as("exactly one traceparent arrives")
                .hasSize(1);
        assertThat(head.value("traceparent")).as("the gateway's").isEqualTo(Recorded.PARENT);
        assertThat(head.value("tracestate")).as("tracestate").isNull();
        assertThat(head.value("baggage")).as("baggage").isNull();
    }

    private static Destination.Answer events(CountDownLatch goOn) {
        return out -> {
            startEvents(out);
            event(out);
            goOn.await(30, TimeUnit.SECONDS);
            event(out);
            out.write("0\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        };
    }

    private static void startEvents(OutputStream out) throws IOException {
        out.write(
                "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n"
                        .getBytes(StandardCharsets.UTF_8));
    }

    private static void event(OutputStream out) throws IOException {
        out.write(
                (Integer.toHexString(EVENT.length()) + "\r\n" + EVENT + "\r\n")
                        .getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static SocketChannel connected(int port) throws IOException {
        return asking(port, request("POST", "model-token"));
    }

    private static SocketChannel asking(int port, String request) throws IOException {
        final SocketChannel task = Destination.connected(port);
        Channels.newOutputStream(task).write(request.getBytes(StandardCharsets.UTF_8));
        return task;
    }

    private static void readUntil(InputStream in, String text) throws IOException {
        final StringBuilder read = new StringBuilder();
        while (read.indexOf(text) < 0) {
            final int next = in.read();
            assertThat(next).as("the answer goes on; so far: %s", read).isNotNegative();
            read.append((char) next);
        }
    }

    private static void awaited(String what, BooleanSupplier state) throws InterruptedException {
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!state.getAsBoolean()) {
            assertThat(System.nanoTime()).as("%s within 30 seconds", what).isLessThan(until);
            Thread.sleep(5);
        }
    }

    private static String request(String method, String token) {
        return method
                + " /v1/planted-segment?planted=marker-query HTTP/1.1\r\nX-Api-Key: "
                + token
                + "\r\n"
                + TASKS_TRACE
                + "Content-Length: 2\r\n\r\n{}";
    }

    private static VaultProxy.Route route(String upstream) {
        return new VaultProxy.Route(upstream, "Authorization", "Bearer ", null);
    }

    /** A broker whose tokens are {@code <route>-token}, the agent's own {@code model-token}. */
    private VaultProxy vault(
            Path dir, String upstream, Map<String, VaultProxy.Route> routes, HttpObserver told) {
        final VaultProxy proxy =
                new VaultProxy(
                        Destination.here(),
                        upstream,
                        presented ->
                                new TokenExchange.Granted(
                                        "the-real-key", presented.replace("-token", "")),
                        "x-api-key",
                        "",
                        null,
                        Map.of(),
                        routes,
                        line -> log.accept(line),
                        Path.of("/nonexistent/porelo-no-authorities"),
                        null,
                        LimitFactors.DEFAULT,
                        null,
                        told,
                        McpSpans.NONE);
        Thread.ofPlatform().daemon().start(proxy);
        return proxy;
    }

    private RepositoryProxy repositories(Path dir, String base) {
        final RepositoryProxy proxy =
                new RepositoryProxy(
                        OWN,
                        Destination.here(),
                        List.of(
                                new RepositoryProxy.Repository(
                                        "corp",
                                        base + "/repository/",
                                        "Authorization",
                                        "Basic the-real-key",
                                        List.of("the-real-key"))),
                        line -> log.accept(line),
                        Path.of("/nonexistent/porelo-no-authorities"),
                        LimitFactors.DEFAULT,
                        recorded);
        Thread.ofPlatform().daemon().start(proxy);
        return proxy;
    }
}
