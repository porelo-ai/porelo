package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.ProviderRecords;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * The broker of a running task and a model credential nothing here renews, from the vault to what
 * the provider receives.
 */
@Timeout(60)
class VaultServeRecordTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    @TempDir Path dir;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    /** The token and account of each request the provider received. */
    private final List<String> received = new CopyOnWriteArrayList<>();

    private HttpServer upstream;

    private PoreloContext context;

    @BeforeEach
    void start() throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext(
                "/",
                exchange -> {
                    received.add(
                            exchange.getRequestHeaders().getFirst("Authorization")
                                    + " "
                                    + exchange.getRequestHeaders().getFirst("X-Account"));
                    exchange.sendResponseHeaders(200, -1);
                    exchange.close();
                });
        upstream.start();
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0)
                        .asking(prompt -> PASSPHRASE.clone());
        final Path providers =
                Files.createDirectories(context.paths().xdg().data().resolve("providers"));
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
    }

    @AfterEach
    void stop() {
        upstream.stop(0);
    }

    /** Harm: work is asked for on one account with another one's token. */
    @Test
    void aNewSignInsTokenAndAccountReachTheProviderTogether() throws Exception {
        signedIn("marker-1", "account-1");
        final CompletableFuture<Integer> served =
                served("--credential-header", "X-Account=account_id");
        assertThat(asked()).isEqualTo(200);

        signedIn("marker-2", "account-2");

        assertThat(asked()).isEqualTo(200);
        assertThat(received)
                .containsExactly("Bearer marker-1 account-1", "Bearer marker-2 account-2");
        assertThat(served.get()).isZero();
        assertThat(out.toString() + err).doesNotContain("marker-");
    }

    /** Harm: everybody is asked for an authorization no sign-in ever answers. */
    @Test
    void anEndedSignInIsRefusedByTheBrokerAndRaisesNoQuestion() throws Exception {
        ProviderRecords.ended(context, "example", ProviderCredentials.OAUTH, false, PASSPHRASE);
        final CompletableFuture<Integer> served = served();

        assertThat(asked()).isEqualTo(503);

        assertThat(received).as("nothing ended is sent").isEmpty();
        assertThat(AuthorizationsNeeded.open(context)).isEmpty();
        assertThat(served.get()).isZero();
        assertThat(out.toString()).contains("'example' has ended");
        assertThat(out.toString() + err).doesNotContain("made-up-value");
    }

    private void signedIn(final String token, final String account) throws IOException {
        new ProviderCredentials(context)
                .store(
                        context.providers().get("example"),
                        new ProviderCredentials.Signed(
                                ProviderCredentials.OAUTH,
                                token,
                                null,
                                null,
                                Map.of(),
                                Map.of("account_id", account),
                                null,
                                Instant.now().plusSeconds(3600)));
    }

    /** Starts the broker for ten seconds, enough to open the vault twice, and waits for it. */
    private CompletableFuture<Integer> served(final String... more) throws Exception {
        final CommandLine line = PoreloCli.commandLine(context);
        line.setOut(new PrintWriter(out, true));
        line.setErr(new PrintWriter(err, true));
        final List<String> arguments =
                new java.util.ArrayList<>(
                        List.of(
                                "vault",
                                "serve",
                                "--port",
                                "0",
                                "--task",
                                "example",
                                "--credential",
                                "credential/example-oauth",
                                "--auth-header",
                                "Authorization",
                                "--auth-prefix",
                                "Bearer ",
                                "--upstream",
                                "http://127.0.0.1:" + upstream.getAddress().getPort(),
                                "--token-file",
                                dir.resolve("t").toString(),
                                "--pid-file",
                                dir.resolve("p").toString(),
                                "--seconds",
                                "10"));
        arguments.addAll(List.of(more));
        final CompletableFuture<Integer> served =
                CompletableFuture.supplyAsync(() -> line.execute(arguments.toArray(String[]::new)));
        while (!out.toString().contains("token     not shown")) {
            assertThat(served).as("%s", err).isNotDone();
            Thread.sleep(20);
        }
        return served;
    }

    /** Sends one request as the task does and returns the answer's status. */
    private int asked() throws Exception {
        final String port =
                out.toString()
                        .lines()
                        .filter(line -> line.startsWith("port "))
                        .findFirst()
                        .orElseThrow()
                        .replaceAll(".*:", "");
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(
                            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/x"))
                                    .header(
                                            "Authorization",
                                            "Bearer " + Files.readString(dir.resolve("t")).strip())
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.discarding())
                    .statusCode();
        }
    }
}
