package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.fuin.porelo.app.HttpsStandIn;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.SignedInForge;
import org.fuin.porelo.app.account.RecordLoan;
import org.fuin.porelo.core.credential.Credential;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/**
 * The broker serves a person's sign-in for reading alone. Harm: the task writes with it on the one
 * route the limit was forgotten on, or goes on with a sign-in the person took back.
 */
@Timeout(120)
class VaultServeLoanTest {

    private static final String API = "https://api.forge.example";

    private static final String BESIDE = "beside";

    @TempDir Path dir;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private SignedInForge forge;

    private RecordLoan loan;

    private HttpsStandIn service;

    private int port;

    @BeforeEach
    void signIn() throws Exception {
        forge = new SignedInForge(dir.resolve("home"));
        forge.signedIn(SignedInForge.record("robin-forge", "https://forge.example/"));
        forge.entry("lent", "plain-entry-marker");
        forge.entry(BESIDE, "other-entry-marker");
        // Another record of the same forge, which answers no reading, so only its token is there.
        forge.signedIn(
                SignedInForge.record(
                        "for-git",
                        "https://forge.example/",
                        new Credential.Scope("git", List.of()),
                        "robin"),
                SignedInForge.OTHER_TOKEN,
                Instant.now().plusSeconds(3600));
        loan = forge.lending().find(SignedInForge.INSTANCE);
        service =
                new HttpsStandIn(
                        dir, "api.forge.example", forge.context().paths().caCertificates());
        try (java.net.ServerSocket free = new java.net.ServerSocket(0)) {
            port = free.getLocalPort();
        }
    }

    @AfterEach
    void stop() throws Exception {
        service.close();
    }

    /** Serves the loan as the broker's first credential, or as a route beside another one. */
    private int serve(final boolean primary, final String written, final String... more) {
        final CommandLine command = PoreloCli.commandLine(forge.context());
        command.setOut(new PrintWriter(out, true));
        command.setErr(new PrintWriter(err, true));
        final String first = primary ? "lent" : BESIDE;
        final String second = primary ? BESIDE : "lent";
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "vault",
                                "serve",
                                "--port",
                                String.valueOf(port),
                                "--credential",
                                first,
                                "--upstream",
                                API,
                                "--auth-header",
                                "Authorization",
                                "--auth-prefix",
                                "Bearer ",
                                "--route",
                                second + "=" + API + "|Authorization|Bearer |",
                                "--route-tokens",
                                dir.resolve("routes").toString(),
                                "--token-file",
                                dir.resolve("t").toString(),
                                "--pid-file",
                                dir.resolve("p").toString(),
                                "--seconds",
                                "10"));
        if (written != null) {
            arguments.addAll(List.of("--loan", "lent=" + written));
        }
        arguments.addAll(List.of(more));
        return command.execute(arguments.toArray(String[]::new));
    }

    private Path token(final boolean primary) {
        return primary ? dir.resolve("t") : dir.resolve("routes/lent.token");
    }

    private CompletableFuture<Integer> serving(final boolean primary, final String... more)
            throws Exception {
        Files.createDirectories(dir.resolve("routes"));
        // A listener just closed takes connections for a moment more, and then resets them.
        while (listens()) {
            Thread.sleep(20);
        }
        final CompletableFuture<Integer> served =
                CompletableFuture.supplyAsync(() -> serve(primary, loan.written(), more));
        while (!listens() || !Files.exists(dir.resolve("t")) || Files.size(dir.resolve("t")) == 0) {
            assertThat(served).as("%s", err).isNotDone();
            Thread.sleep(20);
        }
        return served;
    }

    private boolean listens() {
        try (SocketChannel open = SocketChannel.open(new InetSocketAddress("127.0.0.1", port))) {
            return open.isConnected();
        } catch (final java.io.IOException ex) {
            return false;
        }
    }

    private String send(final Path token, final String method, final String header)
            throws Exception {
        final String request =
                method
                        + " /items/7 HTTP/1.1\r\nAuthorization: Bearer "
                        + Files.readString(token).strip()
                        + "\r\nContent-Length: 0\r\n"
                        + header
                        + "\r\n";
        try (SocketChannel channel = SocketChannel.open(new InetSocketAddress("127.0.0.1", port))) {
            channel.write(ByteBuffer.wrap(request.getBytes(StandardCharsets.UTF_8)));
            return new String(
                    Channels.newInputStream(channel).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** A read arrives at the forge with the lent record's own token, and a write never does. */
    private void readsAlone(final boolean primary) throws Exception {
        final Path token = token(primary);
        assertThat(send(token, "GET", "")).startsWith("HTTP/1.1 200").contains("{\"ok\":true}");
        assertThat(service.arrived())
                .as("what the forge got")
                .containsExactly("GET /items/7 Bearer " + SignedInForge.TOKEN);
        assertThat(send(token, "POST", "")).startsWith("HTTP/1.1 403").contains("GET and HEAD");
        assertThat(send(token, "GET", "X-Method-Override: POST\r\n")).startsWith("HTTP/1.1 403");
        assertThat(service.arrived()).as("no write reached the forge").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aLoanReadsAloneAsTheFirstCredentialAndAsARouteAndTheSameAfterAResume(final boolean primary)
            throws Exception {
        final CompletableFuture<Integer> first = serving(primary);
        readsAlone(primary);
        final Path beside = primary ? dir.resolve("routes/beside.token") : dir.resolve("t");
        assertThat(send(beside, "POST", ""))
                .as("the other credential still writes")
                .startsWith("HTTP/1.1 200");
        assertThat(service.arrived()).containsExactly("POST /items/7 Bearer other-entry-marker");
        final String token = Files.readString(token(primary));
        assertThat(first.get()).as("%s", err).isZero();

        final CompletableFuture<Integer> again = serving(primary, "--reuse-token");
        readsAlone(primary);
        assertThat(token(primary)).as("the task's token is the same").hasContent(token);

        forge.signedIn(SignedInForge.record("another", "https://forge.example/"));
        forge.signedInAsAnother("robin-forge");
        assertThat(send(token(primary), "GET", ""))
                .as("another account signed in under its id")
                .startsWith("HTTP/1.1 503")
                .contains("robin-forge");
        forge.forgetRecords();
        forge.signedIn(SignedInForge.record("another", "https://forge.example/"));
        assertThat(send(token(primary), "GET", ""))
                .as("the record is gone, and another one answers the need")
                .startsWith("HTTP/1.1 503")
                .contains("is gone", "sign-in");
        assertThat(service.arrived()).as("neither reached the forge").isEmpty();
        assertThat(again.get()).as("%s", err).isZero();

        // Harm: the sign-in itself lies where the task or its log can be read.
        assertThat(out.toString() + err)
                .doesNotContain(
                        SignedInForge.TOKEN,
                        SignedInForge.OTHER_TOKEN,
                        SignedInForge.REFRESH,
                        "entry-marker");
        try (Stream<Path> files = Files.walk(dir)) {
            for (final Path file : files.filter(Files::isRegularFile).toList()) {
                assertThat(new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1))
                        .as("%s", file)
                        .doesNotContain(
                                SignedInForge.TOKEN,
                                SignedInForge.OTHER_TOKEN,
                                SignedInForge.REFRESH);
            }
        }
    }

    @Test
    void aLoanThatIsNotRecordedWholeOrGoesElsewhereIsNotServed() {
        assertThat(serve(true, "robin-forge")).isEqualTo(2);
        assertThat(err.toString()).contains("not recorded whole");

        assertThat(serve(true, loan.written().replace("api.forge", "api.other"))).isEqualTo(2);
        assertThat(serve(false, loan.written().replace("api.forge", "api.other"))).isEqualTo(2);
        assertThat(err.toString()).contains("'lent' is lent for another destination");
        assertThat(dir.resolve("t")).doesNotExist();
    }

    /** Harm: a task saved with the record alone goes on with all the sign-in may do. */
    @Test
    void aForgesRecordWithoutALoanIsNotServed() {
        final CommandLine command = PoreloCli.commandLine(forge.context());
        command.setOut(new PrintWriter(out, true));
        command.setErr(new PrintWriter(err, true));

        final int code =
                command.execute(
                        "vault",
                        "serve",
                        "--port",
                        "0",
                        "--credential",
                        "credential/robin-forge",
                        "--upstream",
                        API,
                        "--token-file",
                        dir.resolve("t").toString(),
                        "--pid-file",
                        dir.resolve("p").toString(),
                        "--seconds",
                        "1");

        assertThat(code).isEqualTo(2);
        assertThat(err.toString()).contains("nothing says what it is lent for");
        assertThat(dir.resolve("t")).doesNotExist();
    }
}
