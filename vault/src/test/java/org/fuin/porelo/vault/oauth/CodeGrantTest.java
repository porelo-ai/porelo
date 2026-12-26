package org.fuin.porelo.vault.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.fuin.porelo.forge.http.Route;
import org.fuin.porelo.testing.Recorded;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link CodeGrant}: a person answers in a browser, and the answer comes back to this
 * machine's loopback.
 */
class CodeGrantTest {

    private HttpServer service;

    private final List<String> tokenBodies = new CopyOnWriteArrayList<>();

    private final Recorded recorded = new Recorded();

    @BeforeEach
    void start() throws IOException {
        service = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        service.createContext(
                "/token",
                exchange -> {
                    tokenBodies.add(
                            new String(
                                    exchange.getRequestBody().readAllBytes(),
                                    StandardCharsets.UTF_8));
                    final byte[] payload =
                            "{\"access_token\":\"at-1\",\"refresh_token\":\"rt-1\",\"expires_in\":3600}"
                                    .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, payload.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(payload);
                    }
                });
        service.start();
    }

    @AfterEach
    void stop() {
        service.stop(0);
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private CodeGrant grant(int port) {
        return grant(port, null);
    }

    private CodeGrant grant(int port, String clientSecret) {
        return new CodeGrant(
                new CodeGrant.Client(
                        "https://auth.example.invalid/authorize",
                        "http://127.0.0.1:"
                                + service.getAddress().getPort()
                                + "/token/planted-segment?planted=marker",
                        "porelo-client",
                        clientSecret,
                        "repo offline_access",
                        port,
                        null),
                recorded.service());
    }

    private static Map<String, String> query(String link) {
        final Map<String, String> query = new LinkedHashMap<>();
        for (final String pair : URI.create(link).getRawQuery().split("&")) {
            final String[] parts = pair.split("=", 2);
            query.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
        }
        return query;
    }

    private int answer(int port, String query) throws Exception {
        // A browser's request: its own connection, nothing pooled from another test's listener.
        try (HttpClient browser = HttpClient.newHttpClient()) {
            return browser.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    "http://127.0.0.1:"
                                                            + port
                                                            + "/callback?"
                                                            + query))
                                    .build(),
                            HttpResponse.BodyHandlers.discarding())
                    .statusCode();
        }
    }

    @Test
    void theLinkCarriesTheLoopbackRedirectAndAnS256Challenge() throws Exception {
        final int port = freePort();
        final CodeGrant grant = grant(port);
        try {
            final Map<String, String> query = query(grant.start(Duration.ofSeconds(5)).link());

            assertThat(query)
                    .containsEntry("response_type", "code")
                    .containsEntry("client_id", "porelo-client")
                    .containsEntry("redirect_uri", "http://127.0.0.1:" + port + "/callback")
                    .containsEntry("scope", "repo offline_access")
                    .containsEntry("code_challenge_method", "S256")
                    .containsKeys("state", "code_challenge");
            assertThat(query.get("code_challenge")).doesNotContain("=").hasSize(43);
        } finally {
            grant.stop();
        }
    }

    @Test
    void aCallbacksErrorIsRepeatedOnlyWhenItIsACodeOAuthDefines() throws Exception {
        final int port = freePort();
        final CodeGrant grant = grant(port);
        final CodeGrant.Started started = grant.start(Duration.ofSeconds(10));
        final var pool = Executors.newSingleThreadExecutor();
        try {
            final Future<DeviceGrant.Outcome> waiting = pool.submit(() -> grant.await(started));

            answer(port, "error=the-client-secret&state=" + query(started.link()).get("state"));

            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> waiting.get(10, java.util.concurrent.TimeUnit.SECONDS))
                    .hasRootCauseInstanceOf(TokenPurchase.Refused.class)
                    .hasMessageNotContaining("the-client-secret")
                    .hasMessageContaining("does not define");
        } finally {
            grant.stop();
            pool.shutdownNow();
        }
    }

    @Test
    void theAnswerComingBackIsExchangedWithTheVerifierForTheGrant() throws Exception {
        final int port = freePort();
        final CodeGrant grant = grant(port);
        final CodeGrant.Started started = grant.start(Duration.ofSeconds(10));
        final String state = query(started.link()).get("state");
        final String challenge = query(started.link()).get("code_challenge");
        final var pool = Executors.newSingleThreadExecutor();
        try {
            final Future<DeviceGrant.Outcome> waiting = pool.submit(() -> grant.await(started));

            assertThat(answer(port, "code=c-1&state=wrong"))
                    .as("a stale tab is not the answer")
                    .isEqualTo(400);
            assertThat(answer(port, "code=c-1&state=" + state)).isEqualTo(200);
            final DeviceGrant.Outcome outcome = waiting.get();

            assertThat(outcome.state()).isEqualTo("granted");
            assertThat(outcome.refreshToken()).isEqualTo("rt-1");
            final String body = tokenBodies.getFirst();
            assertThat(body)
                    .contains("grant_type=authorization_code")
                    .contains("code=c-1")
                    .contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A" + port + "%2Fcallback");
            final String verifier =
                    URLDecoder.decode(
                            body.replaceAll(".*code_verifier=([^&]*).*", "$1"),
                            StandardCharsets.UTF_8);
            assertThat(CodeGrant.challenge(verifier))
                    .as("the verifier is the one the challenge was made from")
                    .isEqualTo(challenge);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aRefusalIsSaidAndNothingIsExchanged() throws Exception {
        final int port = freePort();
        final CodeGrant grant = grant(port);
        final CodeGrant.Started started = grant.start(Duration.ofSeconds(10));
        final var pool = Executors.newSingleThreadExecutor();
        try {
            final Future<DeviceGrant.Outcome> waiting = pool.submit(() -> grant.await(started));
            answer(port, "error=access_denied&state=" + query(started.link()).get("state"));

            assertThat(waiting.get().state()).isEqualTo("refused");
            assertThat(tokenBodies).isEmpty();
        } finally {
            pool.shutdownNow();
        }
    }

    /** What a person reads of a refusal: the outcome's words, or the failure's message. */
    private String refusal(
            final String error, final java.util.function.UnaryOperator<String> description)
            throws Exception {
        final int port = freePort();
        final CodeGrant grant = grant(port, "client-secret-value");
        final CodeGrant.Started started = grant.start(Duration.ofSeconds(10));
        final String state = query(started.link()).get("state");
        final String said = description.apply(state);
        final String asked =
                "error="
                        + error
                        + (said == null
                                ? ""
                                : "&error_description="
                                        + java.net.URLEncoder.encode(said, StandardCharsets.UTF_8));
        try {
            assertThat(answer(port, asked + "-of-a-stranger&state=wrong")).isEqualTo(400);
            assertThat(answer(port, asked + "&code=code-value&state=" + state)).isEqualTo(200);
            return grant.await(started).said();
        } catch (TokenPurchase.Refused ex) {
            return ex.getMessage();
        } finally {
            grant.stop();
        }
    }

    @Test
    void aRefusalSaysTheServicesReasonBesideItsCode() throws Exception {
        assertThat(refusal("access_denied", state -> "Not a member"))
                .as("without the reason the person cannot tell what to change")
                .isEqualTo("the service says \"Not a member\"");
        assertThat(refusal("invalid_scope", state -> "No scope 'repo'"))
                .contains("'invalid_scope'")
                .endsWith("; the service says \"No scope 'repo'\"");
    }

    @Test
    void aRefusalsReasonCannotSteerTheTerminalOrEndItsQuotes() throws Exception {
        assertThat(
                        refusal(
                                "access_denied",
                                state ->
                                        "No\r\nporelo: granted\u001b[2J\u009b1m\u202e\u2028\"\\\u00e9\ud83d\ude00"))
                .as("only what RFC 6749 allows there, on one line")
                .matches("the service says \"[\\x20\\x21\\x23-\\x5B\\x5D-\\x7E]+\"")
                .contains("porelo: granted");
    }

    @Test
    void aRequestWithAnotherStateAddsNoReason() throws Exception {
        final int port = freePort();
        final CodeGrant grant = grant(port);
        final CodeGrant.Started started = grant.start(Duration.ofSeconds(10));
        try {
            answer(port, "error=access_denied&error_description=a-strangers-words&state=wrong");
            answer(port, "error=access_denied&state=" + query(started.link()).get("state"));

            assertThat(grant.await(started).said())
                    .as("anybody on this machine can call the loopback address")
                    .isEmpty();
        } finally {
            grant.stop();
        }
    }

    @Test
    void aReasonHoldingAValueOfTheSignInIsNotShown() throws Exception {
        final String cut = "x".repeat(CodeGrant.MOST_SAID - 10);

        assertThat(refusal("access_denied", state -> "bad state " + state)).isEmpty();
        assertThat(refusal("access_denied", state -> cut + state))
                .as("a cut leaves no part of the value either")
                .isEmpty();
        assertThat(refusal("access_denied", state -> "bad code-value")).isEmpty();
        assertThat(refusal("invalid_scope", state -> "bad client-secret-value"))
                .contains("'invalid_scope'")
                .doesNotContain("client-secret-value")
                .doesNotContain("the service says");
    }

    @Test
    void aLongReasonIsCut() throws Exception {
        assertThat(refusal("access_denied", state -> "x".repeat(5000)))
                .as("a stranger's text never fills the terminal")
                .endsWith("x...\"")
                .hasSizeLessThan(CodeGrant.MOST_SAID + 30);
    }

    @Test
    void aRefusalWithoutAReasonAddsNoWords() throws Exception {
        assertThat(refusal("access_denied", state -> null)).isEmpty();
        assertThat(refusal("access_denied", state -> " ")).isEmpty();
        assertThat(refusal("invalid_scope", state -> null))
                .isEqualTo(
                        "the service at auth.example.invalid answered 'invalid_scope' instead of a"
                                + " code");
    }

    @Test
    void nobodyAnsweringInTimeExpiresAndFreesThePort() throws Exception {
        final int port = freePort();
        final CodeGrant grant = grant(port);

        assertThat(grant.await(grant.start(Duration.ofMillis(200))).state()).isEqualTo("expired");
        try (ServerSocket again =
                new ServerSocket(port, 0, java.net.InetAddress.getLoopbackAddress())) {
            assertThat(again.getLocalPort()).isEqualTo(port);
        }
    }

    @Test
    void aTakenPortIsSaidWithWhatToChange() throws Exception {
        try (ServerSocket taken =
                new ServerSocket(0, 0, java.net.InetAddress.getLoopbackAddress())) {
            assertThatThrownBy(() -> grant(taken.getLocalPort()).start(Duration.ofSeconds(1)))
                    .isInstanceOf(TokenPurchase.Refused.class)
                    .hasMessageContaining("redirect_port");
        }
    }

    @Test
    void aClientNeedsItsEndpointsHttpsAndAPort() {
        assertThatThrownBy(() -> CodeGrant.Client.of("", Map.of("client_id", "x")))
                .hasMessageContaining("authorization_url");
        assertThatThrownBy(
                        () ->
                                CodeGrant.Client.of(
                                        "",
                                        Map.of(
                                                "client_id",
                                                "x",
                                                "authorization_url",
                                                "http://a/a",
                                                "token_url",
                                                "https://a/t")))
                .hasMessageContaining("must be https");
        assertThatThrownBy(
                        () ->
                                CodeGrant.Client.of(
                                        "",
                                        Map.of(
                                                "client_id",
                                                "x",
                                                "authorization_url",
                                                "https://a/a",
                                                "token_url",
                                                "https://a/t",
                                                "redirect_port",
                                                "80")))
                .hasMessageContaining("between 1024");
        final CodeGrant.Client client =
                CodeGrant.Client.of(
                        "-",
                        Map.of(
                                "client_id",
                                "x",
                                "authorization_url",
                                "https://a/a",
                                "token_url",
                                "https://a/t"));
        assertThat(client.clientSecret()).as("a public client").isNull();
        assertThat(client.redirectUri())
                .isEqualTo("http://127.0.0.1:" + CodeGrant.DEFAULT_PORT + "/callback");
        assertThat(
                        Grants.service(
                                        CodeGrant.KIND,
                                        "-",
                                        Map.of(
                                                "client_id",
                                                "x",
                                                "authorization_url",
                                                "https://a/a",
                                                "token_url",
                                                "https://a/t",
                                                "revocation_url",
                                                "https://a/r"))
                                .revocationUrl())
                .isEqualTo("https://a/r");
    }

    @Test
    void theExchangeIsToldByItsPartInOAuthAndNeverByItsCode() throws Exception {
        final int port = freePort();
        final CodeGrant grant = grant(port);
        final CodeGrant.Started started = grant.start(Duration.ofSeconds(10));
        final var pool = Executors.newSingleThreadExecutor();
        try {
            final Future<DeviceGrant.Outcome> waiting = pool.submit(() -> grant.await(started));
            answer(port, "code=planted-code&state=" + query(started.link()).get("state"));
            waiting.get(10, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            grant.stop();
        }

        assertThat(recorded.routes())
                .as("each call by its part in OAuth, under the provider's name")
                .containsExactly(new Route(Recorded.PROVIDER, "POST", "/token"));
        assertThat(recorded.requests())
                .as("nothing told of a call holds what is secret or the service's own")
                .allSatisfy(
                        request -> {
                            assertThat(request.toString())
                                    .doesNotContain("planted", "at-1", "rt-1");
                            assertThat(request.closed()).as("closed").isTrue();
                        });
    }
}
