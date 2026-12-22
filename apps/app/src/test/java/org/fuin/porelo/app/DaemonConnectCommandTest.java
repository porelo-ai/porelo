package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.daemon.vault.LockAnswer;
import org.fuin.porelo.contracts.daemon.vault.VaultRoutes;
import org.fuin.porelo.contracts.daemon.vault.VaultServer;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Guard;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.TestDaemon;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Tests for {@link DaemonConnectCommand}, driven against a real server on a real socket.
 *
 * <p>What is being checked is that bytes cross unchanged in both directions, which is the entire
 * job: a bridge that understood the protocol would be a second implementation of it in the least
 * useful place.
 */
class DaemonConnectCommandTest {

    private final StringWriter err = new StringWriter();

    @Test
    void carriesACallToTheDaemonAndTheAnswerBack(@TempDir Path dir) throws Exception {
        final Path socket = dir.resolve("porelod.sock");
        try (TestDaemon server =
                TestDaemon.serving(
                        socket,
                        VaultRoutes.of(
                                TestDaemon.answering(
                                        VaultServer.class,
                                        Map.of(
                                                "lock",
                                                (call, answers) ->
                                                        LockAnswer.builder()
                                                                .keyring(false)
                                                                .holding(0)
                                                                .wasCached(true)
                                                                .build())),
                                call -> Allowed.OWNER,
                                Guard.none()))) {
            final ByteArrayOutputStream answer = new ByteArrayOutputStream();
            DaemonConnectCommand.bridge(
                    socket,
                    new ByteArrayInputStream(
                            """
                            POST /Vault/Lock HTTP/1.1\r
                            Host: localhost\r
                            Content-Type: application/json\r
                            Content-Length: 2\r
                            \r
                            {}"""
                                    .getBytes(StandardCharsets.US_ASCII)),
                    answer);

            assertThat(answer.toString(StandardCharsets.UTF_8))
                    .startsWith("HTTP/1.1 200 ")
                    .contains("\"wasCached\":true");
        }
    }

    @Test
    void carriesEveryByteUnchangedBothWaysAndEachPartAsItArrives(@TempDir Path dir)
            throws Exception {
        // A bridge that buffered would hold a stream's answer back, which is indistinguishable
        // from a daemon that stopped answering; one that read text would change bytes.
        final byte[] every = new byte[256];
        for (int at = 0; at < every.length; at++) {
            every[at] = (byte) at;
        }
        final Path socket = dir.resolve("porelod.sock");
        final CountDownLatch arrived = new CountDownLatch(1);
        final ByteArrayOutputStream answer =
                new ByteArrayOutputStream() {
                    @Override
                    public synchronized void write(byte[] bytes, int from, int length) {
                        super.write(bytes, from, length);
                        arrived.countDown();
                    }
                };
        try (ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(socket));
            final CompletableFuture<byte[]> heard =
                    CompletableFuture.supplyAsync(
                            () -> {
                                try (SocketChannel caller = server.accept()) {
                                    final byte[] sent =
                                            Channels.newInputStream(caller).readAllBytes();
                                    caller.write(ByteBuffer.wrap(every));
                                    if (!arrived.await(10, TimeUnit.SECONDS)) {
                                        throw new AssertionError("the first part was held back");
                                    }
                                    caller.write(ByteBuffer.wrap(every));
                                    return sent;
                                } catch (IOException | InterruptedException ex) {
                                    throw new AssertionError(ex);
                                }
                            });

            DaemonConnectCommand.bridge(socket, new ByteArrayInputStream(every), answer);

            assertThat(heard.get(10, TimeUnit.SECONDS)).as("what was sent").isEqualTo(every);
        }
        assertThat(answer.toByteArray())
                .as("what came back")
                .hasSize(512)
                .startsWith(every)
                .endsWith(every);
    }

    @Test
    void saysSoWhenNoDaemonIsListening(@TempDir Path dir) {

        // On standard error, which ssh keeps separate: a client reading answers must not be handed
        // prose on the channel it is decoding. A runtime directory of its own. With none,
        // XDG_RUNTIME_DIR falls back to the real /run/user/<uid>, and this test then passed or
        // failed depending on whether the machine happened to have a daemon socket lying there - a
        // socket file outlives the process that made it, so an acceptance run hours earlier was
        // enough to turn it red.
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                "XDG_RUNTIME_DIR".equals(name)
                                        ? dir.resolve("run").toString()
                                        : null,
                        dir);
        final PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0);
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(new StringWriter()));
        cmd.setErr(new PrintWriter(err));

        assertThat(cmd.execute("daemon", "connect")).isEqualTo(69);
        assertThat(err.toString()).contains("no daemon socket at").contains("start porelod");
    }
}
