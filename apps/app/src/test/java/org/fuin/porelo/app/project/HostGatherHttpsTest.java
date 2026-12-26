package org.fuin.porelo.app.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.fuin.porelo.app.account.ForgeToken;
import org.fuin.porelo.app.vault.HostGatherRefusal;
import org.fuin.porelo.app.vault.HostGatherRunner;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(30)
class HostGatherHttpsTest {
    @TempDir Path dir;
    private static final String TOKEN = "https-central-test-credential";
    private static final byte[] UPLOAD =
            "001e# service=git-upload-pack\n00000000".getBytes(StandardCharsets.UTF_8);
    private static final byte[] RECEIVE = receiveAdvertisement();

    private static byte[] receiveAdvertisement() {
        final String line = "0".repeat(40) + " capabilities^{}\0report-status delete-refs\n";
        return ("001f# service=git-receive-pack\n0000"
                        + String.format("%04x", line.length() + 4)
                        + line
                        + "0000")
                .getBytes(StandardCharsets.UTF_8);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4})
    void aRefusedWriteCredentialPreventsAllPushesWhileReadsWork(int refusal) throws Exception {
        // A token that may read but not write must refuse before any push, however the forge says
        // it: 1 and 2 refuse the first or second repository with 401, 3 cuts a 401 short, 4 says
        // 403.
        final var server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final var requests = new java.util.concurrent.CopyOnWriteArrayList<String>();
        try {
            final Path ca = configure(server);
            server.createContext(
                    "/",
                    exchange -> {
                        final String route = exchange.getRequestURI().toString();
                        requests.add(exchange.getRequestMethod() + " " + route);
                        final boolean first = route.contains("/first.git/");
                        final boolean receive =
                                route.endsWith("/info/refs?service=git-receive-pack");
                        final boolean denied = receive && (refusal == 1 ? first : !first);
                        assertThat(exchange.getRequestHeaders().getFirst("Authorization"))
                                .as("the endpoint sees the same credential as every Git call")
                                .isEqualTo("Basic " + basic());
                        final byte[] bytes =
                                denied
                                        ? (TOKEN + " " + basic()).getBytes(StandardCharsets.UTF_8)
                                        : receive ? RECEIVE : UPLOAD;
                        exchange.getResponseHeaders()
                                .add(
                                        "Content-Type",
                                        "application/x-git-"
                                                + (receive ? "receive" : "upload")
                                                + "-pack-advertisement");
                        exchange.sendResponseHeaders(
                                denied ? (refusal == 4 ? 403 : 401) : 200,
                                bytes.length + (denied && refusal == 3 ? 100 : 0));
                        try (var output = exchange.getResponseBody()) {
                            output.write(bytes);
                        }
                    });
            server.start();
            final String origin = "https://127.0.0.1:" + server.getAddress().getPort();
            try (var processes =
                    new HostGatherRunner(
                            java.time.Duration.ofSeconds(20),
                            () -> true,
                            org.fuin.porelo.wire.LimitFactors.DEFAULT)) {
                final var config =
                        new HostGatherConfig(
                                "http://127.0.0.1:3001",
                                "acme",
                                ca,
                                List.of(
                                        new HostGatherConfig.Repository(
                                                "first", origin + "/acme/first.git"),
                                        new HostGatherConfig.Repository(
                                                "second", origin + "/acme/second.git")));
                final var gitCalls = new ArrayList<Command>();
                final var flow =
                        new HostGatherFlow(
                                command -> {
                                    if (command.arguments().contains("--dry-run")
                                            || command.arguments().contains("init")
                                            || command.arguments().contains("commit"))
                                        return processes.run(command);
                                    gitCalls.add(command);
                                    return new CommandResult(command, 0, "approved\n", "");
                                },
                                Path.of("/usr/bin/git"),
                                dir);
                final var error =
                        assertThrows(
                                HostGatherRefusal.class,
                                () ->
                                        flow.transfer(
                                                false,
                                                config,
                                                List.of(),
                                                new ForgeToken("host-user", "local-fixture"),
                                                new ForgeToken("central-user", TOKEN),
                                                new PrintWriter(new StringWriter()),
                                                new PrintWriter(new StringWriter()),
                                                (r, s) -> {}));
                if (refusal == 4) {
                    assertThat(error.kind())
                            .as("a forge that refuses writes names the host, not the token")
                            .isEqualTo(HostGatherRefusal.Kind.HOST);
                    assertThat(error.getMessage())
                            .contains("(HTTP 403)", "127.0.0.1:" + server.getAddress().getPort())
                            .contains("no repositories were pushed");
                } else {
                    assertThat(error.kind())
                            .as("real HTTPS status reaches the shared typed result")
                            .isEqualTo(HostGatherRefusal.Kind.CENTRAL_TOKEN_REFUSED);
                    assertThat(error.details())
                            .containsEntry("status", 401)
                            .containsEntry("forge", "127.0.0.1:" + server.getAddress().getPort())
                            .containsEntry("pushed", List.of());
                }
                assertThat(error.toString() + error.details()).doesNotContain(TOKEN, basic());
                assertThat(gitCalls).as("no transfer or credential prompt runs").isEmpty();
                assertThat(requests)
                        .as("the probe asks the receive service and sends no pack")
                        .allMatch(request -> request.startsWith("GET "))
                        .anyMatch(request -> request.contains("service=git-receive-pack"));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aForgeThatNeverAnswersIsACheckThatCouldNotBeMadeAndPushesNothing() throws Exception {
        // A silent central endpoint must end within the service limit and say so as a check, not as
        // Git's own words.
        final var server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final var held = new java.util.concurrent.CountDownLatch(1);
        try {
            final Path ca = configure(server);
            server.createContext(
                    "/",
                    exchange -> {
                        try {
                            held.await(20, java.util.concurrent.TimeUnit.SECONDS);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                        exchange.close();
                    });
            server.start();
            final String origin = "https://127.0.0.1:" + server.getAddress().getPort();
            final var limits =
                    new org.fuin.porelo.wire.LimitFactors(
                            new java.math.BigDecimal("0.1"),
                            java.math.BigDecimal.ONE,
                            java.math.BigDecimal.ONE,
                            java.math.BigDecimal.ONE);
            try (var processes =
                    new HostGatherRunner(java.time.Duration.ofSeconds(20), () -> true, limits)) {
                final var error =
                        assertThrows(
                                HostGatherRefusal.class,
                                () ->
                                        new HostGatherFlow(
                                                        processes,
                                                        Path.of("/usr/bin/git"),
                                                        dir,
                                                        limits)
                                                .transfer(
                                                        false,
                                                        new HostGatherConfig(
                                                                "http://127.0.0.1:3001",
                                                                "acme",
                                                                ca,
                                                                List.of(
                                                                        new HostGatherConfig
                                                                                .Repository(
                                                                                "first",
                                                                                origin
                                                                                        + "/acme/first.git"))),
                                                        List.of(),
                                                        new ForgeToken(
                                                                "host-user", "local-fixture"),
                                                        new ForgeToken("central-user", TOKEN),
                                                        new PrintWriter(new StringWriter()),
                                                        new PrintWriter(new StringWriter()),
                                                        (r, s) -> {}));
                assertThat(error.getMessage())
                        .contains(
                                "first: central authentication could not be checked at 127.0.0.1:",
                                "no repositories were pushed")
                        .doesNotContain("16 MiB", "time limit");
            }
        } finally {
            held.countDown();
            server.stop(0);
        }
    }

    @Test
    void aRedirectCannotCarryAuthorizationToAnotherEndpoint() throws Exception {
        // A central redirect must not lend the person's token or begin any push.
        final var server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final var visited = new java.util.concurrent.CopyOnWriteArrayList<String>();
        try {
            final Path ca = configure(server);
            server.createContext(
                    "/",
                    exchange -> {
                        visited.add(exchange.getRequestURI().getPath());
                        exchange.getResponseHeaders().add("Location", "/stolen");
                        exchange.sendResponseHeaders(302, -1);
                        exchange.close();
                    });
            server.start();
            final String origin = "https://127.0.0.1:" + server.getAddress().getPort();
            try (var runner =
                    new HostGatherRunner(
                            java.time.Duration.ofSeconds(20),
                            () -> true,
                            org.fuin.porelo.wire.LimitFactors.DEFAULT)) {
                final int code =
                        new HostGatherFlow(runner, Path.of("/usr/bin/git"), dir)
                                .run(
                                        false,
                                        new HostGatherConfig(
                                                "http://127.0.0.1:3001",
                                                "acme",
                                                ca,
                                                List.of(
                                                        new HostGatherConfig.Repository(
                                                                "first",
                                                                origin + "/acme/first.git"))),
                                        List.of(),
                                        new ForgeToken("host-user", "local-fixture"),
                                        new ForgeToken("central-user", TOKEN),
                                        new PrintWriter(new StringWriter()),
                                        new PrintWriter(new StringWriter()));
                assertThat(code).as("a redirect cannot authorize a transfer").isNotZero();
                assertThat(visited)
                        .as("only the configured endpoint receives a request")
                        .containsExactly("/acme/first.git/info/refs");
            }
        } finally {
            server.stop(0);
        }
    }

    private Path configure(HttpsServer server) throws Exception {
        final Path store = dir.resolve("fixture.p12");
        final Path ca = dir.resolve("fixture.pem");
        keytool(
                "-genkeypair",
                "-alias",
                "fixture",
                "-keyalg",
                "EC",
                "-dname",
                "CN=127.0.0.1",
                "-ext",
                "san=ip:127.0.0.1",
                "-validity",
                "2",
                "-keystore",
                store.toString());
        keytool(
                "-exportcert",
                "-rfc",
                "-alias",
                "fixture",
                "-keystore",
                store.toString(),
                "-file",
                ca.toString());
        final var keys = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(store)) {
            keys.load(input, "fixture".toCharArray());
        }
        final var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, "fixture".toCharArray());
        final var tls = SSLContext.getInstance("TLS");
        tls.init(managers.getKeyManagers(), null, null);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        return ca;
    }

    private void keytool(String... arguments) {
        final var argv =
                new ArrayList<>(
                        List.of(
                                Path.of(System.getProperty("java.home"), "bin/keytool")
                                        .toString()));
        argv.addAll(List.of(arguments));
        argv.addAll(List.of("-storepass", "fixture"));
        new ProcessCommandRunner()
                .run(
                        Command.of(argv)
                                .in(dir)
                                .withChosenEnvironment(
                                        Map.of(
                                                "PATH",
                                                "/usr/bin:/bin",
                                                "JAVA_TOOL_OPTIONS",
                                                "-XX:-UsePerfData -Djava.io.tmpdir=" + dir)))
                .orFail();
    }

    private static String basic() {
        return Base64.getEncoder()
                .encodeToString(("central-user:" + TOKEN).getBytes(StandardCharsets.UTF_8));
    }
}
