package org.fuin.porelo.vault.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.fuin.porelo.forge.http.Route;
import org.fuin.porelo.testing.Recorded;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link DeviceGrant}: a person decides in a browser elsewhere while the machine waits.
 */
class DeviceGrantTest {

    private HttpServer server;

    private final Deque<String[]> tokenAnswers = new ArrayDeque<>();

    private final List<String> tokenBodies = new CopyOnWriteArrayList<>();

    private final List<Duration> slept = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/device",
                exchange ->
                        answer(
                                exchange,
                                200,
                                """
                {"device_code":"dc-1","user_code":"WDJB-MJHT","verification_uri":"https://example.com/device",
                 "verification_uri_complete":"https://example.com/device?user_code=WDJB-MJHT","expires_in":900,"interval":5}
                """));
        server.createContext(
                "/device-unstated",
                exchange ->
                        answer(
                                exchange,
                                200,
                                """
                {"device_code":"dc-1","user_code":"WDJB-MJHT","verification_uri":"https://example.com/device"}
                """));
        server.createContext(
                "/token",
                exchange -> {
                    tokenBodies.add(
                            new String(
                                    exchange.getRequestBody().readAllBytes(),
                                    StandardCharsets.UTF_8));
                    final String[] next =
                            tokenAnswers.isEmpty()
                                    ? new String[] {"400", "{\"error\":\"authorization_pending\"}"}
                                    : tokenAnswers.poll();
                    answer(exchange, Integer.parseInt(next[0]), next[1]);
                });
        server.createContext(
                "/revoke",
                exchange -> {
                    revokeBodies.add(
                            new String(
                                    exchange.getRequestBody().readAllBytes(),
                                    StandardCharsets.UTF_8));
                    answer(
                            exchange,
                            revokeStatus,
                            revokeStatus == 200 ? "{}" : "{\"error\":\"unsupported_token_type\"}");
                });
        server.start();
    }

    private final List<String> revokeBodies = new CopyOnWriteArrayList<>();

    private int revokeStatus = 200;

    private static void answer(
            com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws IOException {
        final byte[] payload = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, payload.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(payload);
        }
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private DeviceGrant grant() {
        final String base = "http://127.0.0.1:" + server.getAddress().getPort();
        return new DeviceGrant(
                new DeviceGrant.Client(
                        base + "/device",
                        base + "/token",
                        "porelo-client",
                        null,
                        "repo offline_access",
                        base + "/revoke"),
                Recorded.unobserved());
    }

    @Test
    void aFailedPollRepeatsOnlyACodeOAuthDefines() {
        tokenAnswers.add(new String[] {"400", "{\"error\":\"the-client-secret-sent\"}"});

        final DeviceGrant grant = grant();

        assertThatThrownBy(() -> grant.await(grant.start(), slept::add))
                .hasMessageNotContaining("the-client-secret-sent")
                .hasMessageContaining("does not define");
    }

    @Test
    void aRefusedStartRepeatsOnlyACodeOAuthDefines() {
        tokenAnswers.add(new String[] {"400", "{\"error\":\"the-client-secret-sent\"}"});
        final String base = "http://127.0.0.1:" + server.getAddress().getPort();
        final DeviceGrant grant =
                new DeviceGrant(
                        new DeviceGrant.Client(
                                base + "/token",
                                base + "/token",
                                "porelo-client",
                                null,
                                "repo",
                                base + "/revoke"),
                        Recorded.unobserved());

        assertThatThrownBy(grant::start)
                .hasMessageNotContaining("the-client-secret-sent")
                .hasMessageContaining("does not define");
    }

    @Test
    void aLifeTheServiceDoesNotStateIsAssumedAtNoFactor() throws Exception {
        final String base = "http://127.0.0.1:" + server.getAddress().getPort();
        final DeviceGrant grant =
                new DeviceGrant(
                                new DeviceGrant.Client(
                                        base + "/device-unstated",
                                        base + "/token",
                                        "porelo-client",
                                        null,
                                        "repo",
                                        base + "/revoke"),
                                Recorded.unobserved())
                        .limitedBy(
                                org.fuin.porelo.wire.LimitFactors.parse(
                                        "services=10,machines=10,polling=10,retries=10"));

        assertThat(grant.start().expiresIn()).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    void showsTheCompleteLinkAndTheCode() throws Exception {
        final DeviceGrant.Started started = grant().start();

        assertThat(started.link()).isEqualTo("https://example.com/device?user_code=WDJB-MJHT");
        assertThat(started.userCode()).isEqualTo("WDJB-MJHT");
        assertThat(started.interval()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void waitsWhileThePersonDecidesAndSlowsDownWhenAsked() throws Exception {
        tokenAnswers.add(new String[] {"400", "{\"error\":\"authorization_pending\"}"});
        tokenAnswers.add(new String[] {"400", "{\"error\":\"slow_down\"}"});
        tokenAnswers.add(
                new String[] {
                    "200",
                    "{\"access_token\":\"at-1\",\"refresh_token\":\"rt-1\",\"expires_in\":3600}"
                });
        final DeviceGrant grant = grant();

        final DeviceGrant.Outcome outcome = grant.await(grant.start(), slept::add);

        assertThat(outcome.state()).isEqualTo("granted");
        assertThat(outcome.refreshToken()).isEqualTo("rt-1");
        assertThat(slept)
                .containsExactly(
                        Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(10));
        assertThat(tokenBodies.getFirst())
                .contains("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Adevice_code")
                .contains("device_code=dc-1")
                .doesNotContain("client_secret");
    }

    @Test
    void aTokenThatNeverExpiresIsGrantedWithNoExpiryRatherThanAGuessedOne() throws Exception {
        // Forge's device flow for an OAuth app: an access token, no refresh token, no expiry. A
        // guessed expiry made it look like an hour's token with nothing to renew it, which is
        // refused.
        tokenAnswers.add(
                new String[] {
                    "200",
                    "{\"access_token\":\"gho_1\",\"token_type\":\"bearer\","
                            + "\"scope\":\"read:user\"}"
                });
        final DeviceGrant grant = grant();

        final DeviceGrant.Outcome outcome = grant.await(grant.start(), slept::add);

        assertThat(outcome.state()).isEqualTo("granted");
        assertThat(outcome.accessToken()).isEqualTo("gho_1");
        assertThat(outcome.refreshToken()).isNull();
        assertThat(outcome.expiresIn()).isNull();
    }

    @Test
    void saysWhenThePersonRefusedOrLetItExpire() throws Exception {
        tokenAnswers.add(new String[] {"400", "{\"error\":\"access_denied\"}"});
        final DeviceGrant grant = grant();
        assertThat(grant.await(grant.start(), slept::add).state()).isEqualTo("refused");

        tokenAnswers.add(new String[] {"400", "{\"error\":\"expired_token\"}"});
        assertThat(grant.await(grant.start(), slept::add).state()).isEqualTo("expired");
    }

    @Test
    void stopsWaitingWhenTheTimeRunsOut() throws Exception {
        final DeviceGrant grant = grant();
        final DeviceGrant.Started started = grant.start();

        final DeviceGrant.Outcome outcome =
                grant.await(
                        new DeviceGrant.Started(
                                started.deviceCode(),
                                started.userCode(),
                                started.link(),
                                Duration.ofSeconds(12),
                                Duration.ofSeconds(5)),
                        slept::add);

        assertThat(outcome.state()).isEqualTo("expired");
        assertThat(slept).hasSize(3);
    }

    @Test
    void anIntervalOfNothingStillWaitsAndStillEnds() throws Exception {

        // A service answering 'interval: 0' was polled with no pause, and the time waited never
        // grew - so a pending authorization was asked about without end.
        final DeviceGrant grant = grant();
        final DeviceGrant.Started started = grant.start();

        final DeviceGrant.Outcome outcome =
                grant.await(
                        new DeviceGrant.Started(
                                started.deviceCode(),
                                started.userCode(),
                                started.link(),
                                Duration.ofSeconds(3),
                                Duration.ZERO),
                        slept::add);

        assertThat(outcome.state()).isEqualTo("expired");
        assertThat(slept)
                .hasSize(3)
                .allSatisfy(each -> assertThat(each).isEqualTo(Duration.ofSeconds(1)));
    }

    @Test
    void revokesTheRefreshTokenAtTheService() throws Exception {
        final String base = "http://127.0.0.1:" + server.getAddress().getPort();
        Grants.revoke(
                new Grants.Service(base + "/token", "porelo-client", null, base + "/revoke"),
                Recorded.unobserved(),
                "rt-1");

        assertThat(revokeBodies)
                .singleElement()
                .satisfies(
                        body ->
                                assertThat(body)
                                        .contains("token=rt-1")
                                        .contains("token_type_hint=refresh_token")
                                        .contains("client_id=porelo-client"));
    }

    @Test
    void aRefusedOrImpossibleRevocationIsSaid() {
        revokeStatus = 400;
        final String base = "http://127.0.0.1:" + server.getAddress().getPort();
        assertThatThrownBy(
                        () ->
                                Grants.revoke(
                                        new Grants.Service(
                                                base + "/token", "c", null, base + "/revoke"),
                                        Recorded.unobserved(),
                                        "rt-1"))
                .isInstanceOf(TokenPurchase.Refused.class)
                .hasMessageContaining("refused to revoke the grant (400, unsupported_token_type)")
                .hasMessageNotContaining("rt-1");
        assertThatThrownBy(
                        () ->
                                Grants.revoke(
                                        new Grants.Service(base + "/token", "c", null, null),
                                        Recorded.unobserved(),
                                        "rt-1"))
                .hasMessageContaining("revocation_url");
    }

    @Test
    void aClientNeedsItsEndpointsAndHttps() {
        assertThatThrownBy(() -> DeviceGrant.Client.of("", Map.of("client_id", "x")))
                .hasMessageContaining("device_authorization_url");
        assertThatThrownBy(
                        () ->
                                DeviceGrant.Client.of(
                                        "",
                                        Map.of(
                                                "client_id",
                                                "x",
                                                "device_authorization_url",
                                                "http://a/d",
                                                "token_url",
                                                "https://a/t")))
                .hasMessageContaining("must be https");
        assertThat(
                        DeviceGrant.Client.of(
                                        "-",
                                        Map.of(
                                                "client_id",
                                                "x",
                                                "device_authorization_url",
                                                "https://a/d",
                                                "token_url",
                                                "https://a/t"))
                                .clientSecret())
                .as("a public client")
                .isNull();
        assertThatThrownBy(
                        () ->
                                DeviceGrant.Client.of(
                                        "",
                                        Map.of(
                                                "client_id",
                                                "x",
                                                "device_authorization_url",
                                                "https://a/d",
                                                "token_url",
                                                "https://a/t",
                                                "revocation_url",
                                                "http://a/r")))
                .hasMessageContaining("revocation URL must be https");
    }

    @Test
    void theCallsAreToldByTheirPartInOAuthAndNeverByTheirAddressOrToken() throws Exception {
        tokenAnswers.add(
                new String[] {"200", "{\"access_token\":\"at-1\",\"refresh_token\":\"rt-1\"}"});
        final String base = "http://127.0.0.1:" + server.getAddress().getPort();
        final Recorded recorded = new Recorded();
        final DeviceGrant grant =
                new DeviceGrant(
                        new DeviceGrant.Client(
                                base + "/device/planted-segment",
                                base + "/token?planted=marker-query",
                                "porelo-client",
                                null,
                                "repo",
                                base + "/revoke"),
                        recorded.service());

        grant.await(grant.start(), slept::add);
        Grants.revoke(
                new Grants.Service(base + "/token", "porelo-client", null, base + "/revoke"),
                recorded.service(),
                "rt-1");

        assertThat(recorded.routes())
                .as("each call by its part in OAuth, under the provider's name")
                .containsExactly(
                        new Route(Recorded.PROVIDER, "POST", "/device_authorization"),
                        new Route(Recorded.PROVIDER, "POST", "/token"),
                        new Route(Recorded.PROVIDER, "POST", "/revocation"));
        assertThat(recorded.requests())
                .as("nothing told of a call holds what is secret or the service's own")
                .allSatisfy(
                        request -> {
                            assertThat(request.toString())
                                    .doesNotContain(
                                            "planted-segment",
                                            "marker-query",
                                            "dc-1",
                                            "at-1",
                                            "rt-1");
                            assertThat(request.closed()).as("closed").isTrue();
                        });
    }
}
