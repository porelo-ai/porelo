package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.telemetry.TelemetryInMemory.FinishedSpan;
import org.fuin.porelo.telemetry.TelemetryInMemory.Kind;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.oauth.DeviceGrant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Runs real commands against an authorization service and reads their trace. Harm guarded: a call a
 * command waits for is missing from its trace, or is named by the vault entry, which a person named
 * and which may say who their customer is.
 */
class OutgoingCallTraceTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    private static final String ENTRY = "planted-customer";

    @TempDir Path dir;

    private final StringWriter said = new StringWriter();

    private HttpServer service;

    private String base;

    private PoreloContext context;

    @BeforeEach
    void start() throws IOException {
        service = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + service.getAddress().getPort();
        answer(
                "/.well-known/oauth-protected-resource/mcp",
                "{\"resource\":\"BASE/mcp\",\"authorization_servers\":[\"BASE\"]}");
        answer(
                "/.well-known/oauth-authorization-server",
                "{\"issuer\":\"BASE\",\"registration_endpoint\":\"BASE/register\","
                        + "\"device_authorization_endpoint\":\"BASE/device\","
                        + "\"token_endpoint\":\"BASE/token\","
                        + "\"revocation_endpoint\":\"BASE/revoke\"}");
        answer(
                "/register",
                "{\"client_id\":\"marker-client\",\"registration_access_token\":\"marker-value\","
                        + "\"registration_client_uri\":\"BASE/register/one\"}");
        answer(
                "/device",
                "{\"device_code\":\"marker-value\",\"user_code\":\"TEST\","
                        + "\"verification_uri\":\"https://service.example.org/verify\","
                        + "\"expires_in\":60,\"interval\":1}");
        answer(
                "/token",
                "{\"access_token\":\"marker-value\",\"refresh_token\":\"marker-value\","
                        + "\"expires_in\":3600}");
        answer("/revoke", "{}");
        service.start();
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0)
                        .asking(prompt -> PASSPHRASE.clone());
        context.vault()
                .write(
                        Map.of(
                                ENTRY,
                                new VaultEntry(
                                        "-",
                                        DeviceGrant.KIND,
                                        Map.of("resource_url", base + "/mcp", "scopes", "read"))),
                        PASSPHRASE);
        context.requireOpener();
    }

    @AfterEach
    void stop() {
        service.stop(0);
    }

    @Test
    void theCallsOfACommandStandUnderItInOneTraceAndNameNoEntry() {
        final TelemetryInMemory authorized = run("vault", "authorize", ENTRY);

        callsUnder(
                authorized,
                "vault authorize",
                "GET /.well-known/oauth-protected-resource",
                "GET /.well-known/oauth-authorization-server",
                "POST /registration",
                "POST /device_authorization",
                "POST /token");

        callsUnder(
                run("vault", "remove", ENTRY),
                "vault remove",
                "POST /revocation",
                "DELETE /registration");
    }

    private TelemetryInMemory run(final String... words) {
        final TelemetryInMemory telemetry =
                TelemetryInMemory.process(
                        "porelo", "1", Map.of(), new PrintStream(OutputStream.nullOutputStream()));
        final CommandLine porelo =
                CommandTelemetry.recording(PoreloCli.commandLine(context), () -> telemetry);
        porelo.setOut(new PrintWriter(said));
        porelo.setErr(new PrintWriter(said));

        assertThat(porelo.execute(words)).as("%s", said).isZero();

        return telemetry;
    }

    private static void callsUnder(
            final TelemetryInMemory telemetry, final String command, final String... calls) {
        final FinishedSpan whole =
                telemetry.spans().stream()
                        .filter(span -> span.name().equals(command))
                        .findFirst()
                        .orElseThrow();
        assertThat(telemetry.spans())
                .filteredOn(span -> span.kind() == Kind.CLIENT)
                .as("each call under the command, in its trace, by a fixed word")
                .isNotEmpty()
                .allSatisfy(
                        call -> {
                            assertThat(call.parentId()).isEqualTo(whole.spanId());
                            assertThat(call.traceId()).isEqualTo(whole.traceId());
                            assertThat(call.attributes())
                                    .containsEntry("porelo.target", "credential");
                        })
                .extracting(FinishedSpan::name)
                .contains(calls);
        assertThat(telemetry.spans().toString() + telemetry.measures())
                .as("what leaves the machine")
                .doesNotContain("planted", "marker");
    }

    private void answer(final String path, final String json) {
        final byte[] payload = json.replace("BASE", base).getBytes(StandardCharsets.UTF_8);
        service.createContext(
                path,
                exchange -> {
                    exchange.getRequestBody().readAllBytes();
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    if ("DELETE".equals(exchange.getRequestMethod())) {
                        exchange.sendResponseHeaders(204, -1);
                        exchange.close();
                        return;
                    }
                    exchange.sendResponseHeaders(
                            path.equals("/register") ? 201 : 200, payload.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(payload);
                    }
                });
    }
}
