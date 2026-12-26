package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.telemetry.TelemetryInMemory.FinishedSpan;
import org.fuin.porelo.telemetry.TelemetryInMemory.Kind;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Runs the commands that serve a task and reads what they record. Harm guarded: a task's call that
 * no trace shows, one a task hangs into a trace it chose, or one whose words or answer leave the
 * machine with it.
 */
class ServedTaskTraceTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    private static final String STARTED = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01";

    /** What the task's own request names. */
    private static final String CHOSEN = "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01";

    /** The port the broker is started on. */
    private final int port = freePort();

    private static int freePort() {
        try (java.net.ServerSocket free = new java.net.ServerSocket(0)) {
            return free.getLocalPort();
        } catch (final java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    @TempDir Path dir;

    private final StringWriter err = new StringWriter();

    private final List<String> services = new ArrayList<>();

    private final TelemetryInMemory telemetry =
            TelemetryInMemory.service(
                    "test", "1", Map.of(), new PrintStream(OutputStream.nullOutputStream()));

    private PoreloContext context;

    @BeforeEach
    void open() throws Exception {
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0)
                        .asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.paths().xdg().data());
        context.vault().write(Map.of("provider-a", VaultEntry.of("marker-key")), PASSPHRASE);
        context.openerAsking(false, new PrintWriter(Writer.nullWriter()));
    }

    @Test
    void aCallThroughTheGatewayIsInATraceOfItsOwnThatLinksTheTasks() throws Exception {
        final Path token = dir.resolve("t");

        serve(
                "502",
                token,
                () -> "Authorization: Bearer " + Files.readString(token).strip() + "\r\n",
                "/v1/marker-path",
                "vault",
                "serve",
                "--credential",
                "provider-a",
                "--upstream",
                "https://127.0.0.1:1/",
                "--token-file",
                token.toString());

        assertThat(services).containsExactly("porelo-vault");
        linksTheTask();
    }

    @Test
    void aCallToAPackageRepositoryIsInATraceOfItsOwnThatLinksTheTasks() throws Exception {
        declareRepository("https://127.0.0.1:1/");

        serve(
                "502",
                dir.resolve("t"),
                () -> "",
                "/{token}/corp/marker-path",
                "vault",
                "repositories",
                "--token-file",
                dir.resolve("t").toString(),
                "--repository",
                "corp=corp-nexus|https://127.0.0.1:1/m/");

        assertThat(services).containsExactly("porelo-repositories");
        linksTheTask();
    }

    @Test
    void nothingOfAnAnswerThroughTheGatewayLeavesTheMachine() throws Exception {
        final Path token = dir.resolve("t");
        try (Answering upstream = new Answering()) {
            final String answer =
                    serve(
                            "200",
                            token,
                            () ->
                                    "Authorization: Bearer "
                                            + Files.readString(token).strip()
                                            + "\r\n",
                            "/v1/marker-path?q=marker-query",
                            "vault",
                            "serve",
                            "--credential",
                            "provider-a",
                            "--upstream",
                            upstream.address(),
                            "--token-file",
                            token.toString());

            answeredWithoutATrace(answer);
        }
    }

    @Test
    void nothingOfAnAnswerOfAPackageRepositoryLeavesTheMachine() throws Exception {
        try (Answering upstream = new Answering()) {
            declareRepository(upstream.address());

            final String answer =
                    serve(
                            "200",
                            dir.resolve("t"),
                            () -> "",
                            "/{token}/corp/marker-path?q=marker-query",
                            "vault",
                            "repositories",
                            "--token-file",
                            dir.resolve("t").toString(),
                            "--repository",
                            "corp=corp-nexus|" + upstream.address() + "m/");

            answeredWithoutATrace(answer);
        }
    }

    private void answeredWithoutATrace(final String answer) {
        assertThat(answer).as("the task got the answer").contains("marker-body");
        assertThat(only(Kind.SERVER).failed()).as("the upstream answered").isFalse();
        assertThat(only(Kind.CLIENT).failed()).as("the upstream answered").isFalse();
        holdsNothingOfTheTask();
    }

    private void holdsNothingOfTheTask() {
        assertThat(telemetry.spans().toString() + telemetry.measures() + telemetry.lines())
                .as("what leaves the machine holds nothing of the task's request or its answer")
                .doesNotContain("marker", CHOSEN.substring(3, 35), "porelo_pt_");
    }

    private void declareRepository(final String address) throws IOException {
        final Path secret = Files.writeString(dir.resolve("secret"), "marker-password-0123");
        final Path records = context.paths().xdg().config().resolve("credentials.yml");
        Files.createDirectories(records.getParent());
        Files.writeString(
                records,
                """
                credentials:
                  - id: corp-nexus
                    instance: {adapter: packages, address: '%s'}
                    holder: {kind: PERSON}
                    account: {login: builder}
                    kind: basic
                    source: FILE
                    location: '%s'
                    confirmed: false
                """
                        .formatted(address, secret));
    }

    private void linksTheTask() {
        final FinishedSpan request = only(Kind.SERVER);
        final FinishedSpan call = only(Kind.CLIENT);
        assertThat(telemetry.spans()).as("no span for the serving itself").hasSize(2);
        assertThat(request.links()).as("the trace Porelo handed").containsExactly(STARTED);
        assertThat(request.parentId()).as("a trace of its own").isNull();
        assertThat(request.failed()).as("nothing listens there").isTrue();
        assertThat(call.parentId()).isEqualTo(request.spanId());
        holdsNothingOfTheTask();
    }

    private FinishedSpan only(final Kind kind) {
        assertThat(telemetry.spans()).filteredOn(span -> span.kind() == kind).hasSize(1);
        return telemetry.spans().stream()
                .filter(span -> span.kind() == kind)
                .findFirst()
                .orElseThrow();
    }

    /** The task's credential as a header line, read once the command serves. */
    @FunctionalInterface
    private interface Header {
        String line() throws Exception;
    }

    /** Serves until the one request was answered with a status, and returns the answer. */
    private String serve(
            final String status,
            final Path ready,
            final Header header,
            final String path,
            final String... words)
            throws Exception {
        final CommandLine line =
                CommandTelemetry.recording(
                        PoreloCli.commandLine(context),
                        () -> {
                            throw new AssertionError("no command's telemetry is opened");
                        },
                        service -> {
                            services.add(service);
                            return telemetry;
                        },
                        STARTED);
        line.setOut(new PrintWriter(Writer.nullWriter()));
        line.setErr(new PrintWriter(err, true));
        final List<String> arguments = new ArrayList<>(List.of(words));
        arguments.addAll(
                List.of(
                        "--port",
                        String.valueOf(port),
                        "--pid-file",
                        dir.resolve("p").toString(),
                        "--seconds",
                        "5"));
        final CompletableFuture<Integer> served =
                CompletableFuture.supplyAsync(() -> line.execute(arguments.toArray(String[]::new)));
        while (!served.isDone() && (!Files.exists(ready) || Files.size(ready) == 0)) {
            Thread.sleep(20);
        }
        assertThat(served.isDone()).as("%s", err).isFalse();
        final String answer;
        try (SocketChannel channel = SocketChannel.open(new InetSocketAddress("127.0.0.1", port))) {
            channel.write(
                    ByteBuffer.wrap(
                            ("GET "
                                            + path.replace(
                                                    "{token}", Files.readString(ready).strip())
                                            + " HTTP/1.1\r\n"
                                            + header.line()
                                            + "Traceparent: "
                                            + CHOSEN
                                            + "\r\n\r\n")
                                    .getBytes(StandardCharsets.UTF_8)));
            answer =
                    new String(
                            Channels.newInputStream(channel).readAllBytes(),
                            StandardCharsets.UTF_8);
            assertThat(answer).as("%s", err).startsWith("HTTP/1.1 " + status);
        }
        assertThat(served.get()).as("%s", err).isZero();
        return answer;
    }

    /** An upstream on this machine, trusted by the account, that answers with markers. */
    private final class Answering implements AutoCloseable {

        private static final String PASSWORD = "test-password";

        private final HttpsServer server;

        Answering() throws Exception {
            final Path authority = context.paths().caCertificates();
            Files.createDirectories(authority.getParent());
            keytool(
                    "-genkeypair",
                    "-alias",
                    "upstream",
                    "-keyalg",
                    "EC",
                    "-dname",
                    "CN=127.0.0.1",
                    "-ext",
                    "san=ip:127.0.0.1");
            keytool("-exportcert", "-rfc", "-alias", "upstream", "-file", authority.toString());
            final KeyStore keys = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(dir.resolve("upstream.p12"))) {
                keys.load(in, PASSWORD.toCharArray());
            }
            final KeyManagerFactory managers =
                    KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            managers.init(keys, PASSWORD.toCharArray());
            final SSLContext tls = SSLContext.getInstance("TLS");
            tls.init(managers.getKeyManagers(), null, null);
            server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setHttpsConfigurator(new HttpsConfigurator(tls));
            server.createContext(
                    "/",
                    exchange -> {
                        try (exchange) {
                            final byte[] body =
                                    "{\"text\":\"marker-body\"}".getBytes(StandardCharsets.UTF_8);
                            exchange.getResponseHeaders().set("Content-Type", "application/json");
                            exchange.getResponseHeaders().set("X-Request-Id", "marker-header");
                            exchange.sendResponseHeaders(200, body.length);
                            exchange.getResponseBody().write(body);
                        }
                    });
            server.start();
        }

        String address() {
            return "https://127.0.0.1:" + server.getAddress().getPort() + "/";
        }

        private void keytool(final String... arguments) throws Exception {
            final List<String> command =
                    new ArrayList<>(
                            List.of(
                                    Path.of(System.getProperty("java.home"), "bin", "keytool")
                                            .toString()));
            command.addAll(List.of(arguments));
            command.addAll(
                    List.of(
                            "-keystore",
                            dir.resolve("upstream.p12").toString(),
                            "-storepass",
                            PASSWORD));
            final Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            final String said =
                    new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(process.waitFor()).as(said).isZero();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
