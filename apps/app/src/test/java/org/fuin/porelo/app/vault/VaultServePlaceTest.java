package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Tests where a broker listens. Harm: a start takes a broker for up that nobody can reach, or one
 * whose port another program answers at.
 */
@Timeout(60)
class VaultServePlaceTest {

    private static final InetAddress LOOPBACK = InetAddress.ofLiteral("127.0.0.1");

    @TempDir Path dir;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    @Test
    void itAnswersAtItsPortAndSaysIt() throws Exception {
        final CompletableFuture<Integer> served =
                CompletableFuture.supplyAsync(() -> serve("--port", "0", "--seconds", "5"));
        final Matcher port = Pattern.compile("port {6}127\\.0\\.0\\.1:(\\d+)\\R").matcher("");
        while (!port.reset(out.toString()).find()) {
            assertThat(served).as("%s", err).isNotDone();
            Thread.sleep(20);
        }

        try (Socket client = new Socket(LOOPBACK, Integer.parseInt(port.group(1)))) {
            client.setSoTimeout(5000);
            client.getOutputStream()
                    .write("GET / HTTP/1.1\r\nHost: a\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            assertThat(new String(client.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
                    .startsWith("HTTP/1.1 401");
        }
        assertThat(out.toString())
                .as("the token is not said")
                .doesNotContain(Files.readString(dir.resolve("t")));
        assertThat(served.get()).as("%s", err).isZero();
    }

    @Test
    void aPortAnotherProgramHasEndsItBeforeATokenIsWritten() throws Exception {
        try (ServerSocket taken = new ServerSocket(0, 1, LOOPBACK)) {
            assertThat(serve("--port", String.valueOf(taken.getLocalPort()), "--seconds", "1"))
                    .isEqualTo(70);
            assertThat(err.toString()).contains("127.0.0.1:" + taken.getLocalPort());
        }
        assertThat(dir.resolve("t")).doesNotExist();
    }

    @Test
    void withoutAPlaceOrWithNoPortNumberItIsRefused() {
        assertThat(serve()).isEqualTo(2);
        assertThat(err.toString()).contains("--port or --socket is needed");
        assertThat(serve("--port", "65536")).isEqualTo(2);
        assertThat(dir.resolve("t")).doesNotExist();
    }

    private int serve(final String... more) {
        final PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(
                                XdgPaths.of(
                                        name ->
                                                switch (name) {
                                                    case "XDG_STATE_HOME" ->
                                                            dir.resolve("state").toString();
                                                    case "XDG_RUNTIME_DIR" ->
                                                            dir.resolve("run").toString();
                                                    default -> null;
                                                },
                                        dir),
                                dir.resolve("bin")),
                        arguments -> 0);
        final CommandLine porelo = PoreloCli.commandLine(context);
        porelo.setOut(new PrintWriter(out));
        porelo.setErr(new PrintWriter(err));
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "vault",
                                "serve",
                                "--task",
                                "example",
                                "--container",
                                "porelo-shop-example",
                                "--credential",
                                "docs",
                                "--auth-header",
                                "",
                                "--upstream",
                                "https://127.0.0.1:1/mcp",
                                "--mcp-server",
                                "docs",
                                "--mcp-journal",
                                dir.resolve("j").toString(),
                                "--token-file",
                                dir.resolve("t").toString(),
                                "--pid-file",
                                dir.resolve("p").toString()));
        arguments.addAll(List.of(more));
        return porelo.execute(arguments.toArray(String[]::new));
    }
}
