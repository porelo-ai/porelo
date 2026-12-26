package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.ToolRelease;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.oauth.TokenPurchase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * {@code porelo vault serve} with an MCP server as its first credential. Harm: the first of a
 * task's servers is passed through unread while every other one is judged.
 */
class VaultServeMcpServerTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    private static final String CALL =
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"look_up\"}}";

    private static final String TASK = "porelo-shop-example";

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
        Files.createDirectories(context.paths().tasks().containerState(TASK));
        VaultServeGrantTest.release(context, TASK, "{docs: {tools: [look_up]}}");
        RunPlace.record(
                context,
                TASK,
                null,
                TaskParts.withoutGate(false, false)
                        .granted(
                                Map.of(
                                        "docs",
                                        ToolRelease.of(Map.of("tools", List.of("look_up"))))));
    }

    @Test
    void aServerWithAKeyIsRead() throws Exception {
        holds(VaultEntry.of("key-marker"));

        assertThat(asked("Authorization")).as("%s", err).startsWith("HTTP/1.1 502");

        assertThat(journal()).contains("\"server\":\"docs\"", "\"tool\":\"look_up\"");
        assertThat(journal() + err).doesNotContain("key-marker");
    }

    @Test
    void aServerWithoutAKeyIsReadAndNeedsNoEntry() throws Exception {
        holds(null);

        assertThat(asked("")).as("%s", err).startsWith("HTTP/1.1 502");

        assertThat(journal()).contains("\"server\":\"docs\"", "\"tool\":\"look_up\"");
    }

    /** Harm: a secret of another purpose is spent, or refuses the start, for its name alone. */
    @Test
    void anEntryNamedAsAServerWithoutAKeyIsNeverRead() throws Exception {
        // Such an entry without its settings is refused where it is read.
        holds(new VaultEntry("key-marker", TokenPurchase.KIND, Map.of()));

        assertThat(asked("")).as("%s", err).startsWith("HTTP/1.1 502");

        assertThat(journal()).contains("\"server\":\"docs\"");
    }

    private void holds(final @org.jspecify.annotations.Nullable VaultEntry entry) {
        context.vault().write(entry == null ? Map.of() : Map.of("docs", entry), PASSPHRASE);
        context.openerAsking(false, new PrintWriter(Writer.nullWriter()));
    }

    private String journal() throws Exception {
        return Files.readString(dir.resolve("j"));
    }

    /** Serves until the one call is answered; the server's port is one nothing listens on. */
    private String asked(final String header) throws Exception {
        final CommandLine line = PoreloCli.commandLine(context);
        line.setOut(new PrintWriter(Writer.nullWriter()));
        line.setErr(new PrintWriter(err, true));
        final List<String> arguments =
                List.of(
                        "vault",
                        "serve",
                        "--port",
                        String.valueOf(port),
                        "--credential",
                        "docs",
                        "--auth-header",
                        header,
                        "--upstream",
                        "https://127.0.0.1:1/mcp",
                        "--token-file",
                        dir.resolve("t").toString(),
                        "--pid-file",
                        dir.resolve("p").toString(),
                        "--seconds",
                        "5",
                        "--mcp-server",
                        "docs",
                        "--container",
                        TASK,
                        "--mcp-journal",
                        dir.resolve("j").toString());
        final CompletableFuture<Integer> served =
                CompletableFuture.supplyAsync(() -> line.execute(arguments.toArray(String[]::new)));
        final Path token = dir.resolve("t");
        while (!served.isDone() && (!Files.exists(token) || Files.size(token) == 0)) {
            Thread.sleep(20);
        }
        if (served.isDone()) {
            return "exit " + served.get();
        }
        final String said = send(Files.readString(token).strip());
        assertThat(served.get()).as("%s", err).isZero();
        return said;
    }

    private String send(final String token) throws Exception {
        try (SocketChannel channel = SocketChannel.open(new InetSocketAddress("127.0.0.1", port))) {
            channel.write(
                    ByteBuffer.wrap(
                            ("POST / HTTP/1.1\r\nAuthorization: Bearer "
                                            + token
                                            + "\r\nContent-Type: application/json\r\nContent-Length: "
                                            + CALL.length()
                                            + "\r\n\r\n"
                                            + CALL)
                                    .getBytes(StandardCharsets.UTF_8)));
            return new String(
                    Channels.newInputStream(channel).readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
