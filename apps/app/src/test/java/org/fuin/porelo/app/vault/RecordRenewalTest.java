package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.oauth.TokenPurchase;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A provider's sign-in record renewed on the host: once whichever task's broker gets there first,
 * never twice, and a refusal leaves the record as it was.
 */
class RecordRenewalTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    private final Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);

    @TempDir Path dir;

    private HttpServer server;

    private final List<String> bodies = new CopyOnWriteArrayList<>();

    private final AtomicReference<String> answer =
            new AtomicReference<>(
                    "{\"access_token\":\"at-2\",\"refresh_token\":\"rt-2\",\"expires_in\":28800}");

    private final AtomicReference<Integer> status = new AtomicReference<>(200);

    private final StringWriter err = new StringWriter();

    private PoreloContext context;

    private ProviderDefinition provider;

    private ProviderCredentials credentials;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/token",
                exchange -> {
                    bodies.add(
                            new String(
                                    exchange.getRequestBody().readAllBytes(),
                                    StandardCharsets.UTF_8));
                    final byte[] payload = answer.get().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(status.get(), payload.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(payload);
                    }
                });
        server.start();
        final XdgPaths xdg = XdgPaths.of(name -> null, dir);
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .asking(prompt -> PASSPHRASE.clone());
        final Path providers = Files.createDirectories(xdg.data().resolve("providers"));
        Files.writeString(
                providers.resolve("example.yaml"),
                """
                name: example
                upstream: https://provider.example.org
                dialects: {dialect-a: ""}
                token_env: {_default: EXAMPLE_API_KEY}
                """);
        context.vault().write(Map.of(), PASSPHRASE);
        context.openerAsking(false, new PrintWriter(Writer.nullWriter()));
        provider = context.providers().get("example");
        credentials = new ProviderCredentials(context);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void signedIn(final Instant ends) throws IOException {
        credentials.store(
                provider,
                ProviderCredentials.Signed.of(
                        ProviderCredentials.OAUTH,
                        "at-1",
                        "rt-1",
                        null,
                        Map.of(
                                ProviderCredentials.TOKEN_URL,
                                "http://127.0.0.1:" + server.getAddress().getPort() + "/token",
                                ProviderCredentials.CLIENT_ID,
                                "client-one"),
                        ends));
    }

    private RecordRenewal broker() {
        return new RecordRenewal(
                context,
                credentials.held(provider, "oauth", List.of()).orElseThrow(),
                new org.fuin.porelo.forge.http.Http(
                        HttpClient.newHttpClient(), org.fuin.porelo.forge.http.HttpObserver.NONE),
                Clock.fixed(now, ZoneOffset.UTC),
                new PrintWriter(err),
                LimitFactors.DEFAULT);
    }

    @Test
    void aTokenThatIsStillGoodIsUsedAndNothingIsBought() throws Exception {
        signedIn(now.plusSeconds(3600));

        assertThat(broker().current()).isEqualTo("at-1");
        assertThat(bodies).as("nothing was asked of the service").isEmpty();
    }

    @Test
    void aTokenThatEndsSoonIsRenewedIntoTheRecordAndASecondBrokerTakesWhatTheFirstBought()
            throws Exception {
        signedIn(now.plusSeconds(10));
        final RecordRenewal first = broker();
        final RecordRenewal second = broker();

        assertThat(first.current()).isEqualTo("at-2");
        assertThat(second.current())
                .as("the second finds the token the first wrote, and buys none")
                .isEqualTo("at-2");

        assertThat(bodies).as("one purchase, whichever broker came first").hasSize(1);
        assertThat(bodies.get(0)).contains("refresh_token=rt-1");
        final var held = credentials.held(provider, "oauth", List.of()).orElseThrow();
        assertThat(held.view().value()).isEqualTo("at-2");
        assertThat(credentials.lend(held.record()).orElseThrow().refreshToken())
                .as("the rotated refresh token is kept with it")
                .isEqualTo("rt-2");
        assertThat(held.record().expires()).isEqualTo(now.plusSeconds(28800).toString());
        assertThat(err.toString()).contains("renewed the sign-in for 'example'");
        assertThat(err.toString()).doesNotContain("at-2", "rt-2");
    }

    @Test
    void aRefusedRenewalLeavesTheRecordAsItWasAndIsSaid() throws Exception {
        signedIn(now.plusSeconds(10));
        status.set(400);
        answer.set("{\"error\":\"invalid_grant\"}");

        assertThatThrownBy(() -> broker().current())
                .isInstanceOf(TokenPurchase.Refused.class)
                .hasMessageContaining("'example'")
                .hasMessageContaining("porelo vault login");

        final var held = credentials.held(provider, "oauth", List.of()).orElseThrow();
        assertThat(held.view().value()).as("the token as it was").isEqualTo("at-1");
        assertThat(credentials.lend(held.record()).orElseThrow().refreshToken()).isEqualTo("rt-1");
    }

    /** Harm: after a new sign-in the token of one account is sent with the other account's id. */
    @Test
    void aSignInMadeAnewIsTakenWithWhatIsSentBesideItsToken() throws Exception {
        carrying("at-1", "account-1", now.plusSeconds(10));
        final RecordRenewal broker = broker();
        carrying("at-9", "account-9", now.plusSeconds(3600));

        final var entry = broker.entry();

        assertThat(entry.value()).isEqualTo("at-9");
        assertThat(entry.settings()).containsEntry("account_id", "account-9");
        assertThat(bodies).isEmpty();
    }

    /** Harm: the person signs in again and again, since nothing says what the task waits for. */
    @Test
    void aSignInRenewedInAnotherWayIsNotTakenAndTheRefusalNamesStoppingAndStarting()
            throws Exception {
        signedIn(now.plusSeconds(10));
        final RecordRenewal broker = broker();
        credentials.store(
                provider,
                ProviderCredentials.Signed.of(
                        ProviderCredentials.OAUTH,
                        "at-9",
                        null,
                        null,
                        Map.of(),
                        now.plusSeconds(3600)));

        assertThatThrownBy(broker::current)
                .isInstanceOf(TokenPurchase.Refused.class)
                .hasMessageContaining("porelo task stop")
                .hasMessageContaining("porelo task start")
                .hasMessageNotContaining("at-9");
        assertThat(bodies).isEmpty();
    }

    /** Harm: a task goes on failing for a moment after the person signed in, and gives up. */
    @Test
    void aSignInMadeRightAfterARefusalIsUsedAtOnce() throws Exception {
        signedIn(now.plusSeconds(10));
        status.set(400);
        answer.set("{\"error\":\"invalid_grant\"}");
        final RecordRenewal broker = broker();
        assertThatThrownBy(broker::current).isInstanceOf(TokenPurchase.Ended.class);
        assertThatThrownBy(broker::current).isInstanceOf(TokenPurchase.Ended.class);
        assertThat(bodies).as("the refusal is remembered meanwhile").hasSize(1);

        carrying("at-9", null, now.plusSeconds(3600));

        assertThat(broker.current()).isEqualTo("at-9");
    }

    private void carrying(final String token, final String account, final Instant ends)
            throws IOException {
        credentials.store(
                provider,
                new ProviderCredentials.Signed(
                        ProviderCredentials.OAUTH,
                        token,
                        "rt-1",
                        null,
                        Map.of(
                                ProviderCredentials.TOKEN_URL,
                                "http://127.0.0.1:" + server.getAddress().getPort() + "/token",
                                ProviderCredentials.CLIENT_ID,
                                "client-one"),
                        account == null ? Map.of() : Map.of("account_id", account),
                        null,
                        ends));
    }
}
