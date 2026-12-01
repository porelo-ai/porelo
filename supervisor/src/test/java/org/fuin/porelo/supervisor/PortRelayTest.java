package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link PortRelay}: the two halves of a task's forwarded port, chained as they run,
 * carry a connection from the host's loopback to the task's port, and the half in the task listens
 * only on a socket file in an owner-only directory.
 */
class PortRelayTest {

    @TempDir Path dir;

    /** A server standing in for the one in the task: it answers each request with one line. */
    private static ServerSocketChannel server() throws IOException {
        final ServerSocketChannel server = ServerSocketChannel.open();
        server.bind(new InetSocketAddress(java.net.InetAddress.ofLiteral("127.0.0.1"), 0));
        Thread.ofVirtual()
                .start(
                        () -> {
                            try (server) {
                                while (true) {
                                    try (SocketChannel client = server.accept()) {
                                        final ByteBuffer asked = ByteBuffer.allocate(64);
                                        client.read(asked);
                                        asked.flip();
                                        final String line =
                                                "served "
                                                        + StandardCharsets.US_ASCII
                                                                .decode(asked)
                                                                .toString()
                                                                .strip()
                                                        + "\n";
                                        client.write(
                                                ByteBuffer.wrap(
                                                        line.getBytes(StandardCharsets.US_ASCII)));
                                    }
                                }
                            } catch (IOException ex) {
                                // Closed with the test.
                            }
                        });
        return server;
    }

    private Path ownerOnlyDirectory() throws IOException {
        final Path made = dir.resolve("port-8080");
        Files.createDirectory(
                made,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        return made;
    }

    private static String ask(InetSocketAddress address, String what) throws IOException {
        try (SocketChannel client = SocketChannel.open(address)) {
            client.write(ByteBuffer.wrap((what + "\n").getBytes(StandardCharsets.US_ASCII)));
            final ByteBuffer answer = ByteBuffer.allocate(64);
            while (client.read(answer) >= 0
                    && answer.position() < ("served " + what + "\n").length()) {
                // Read until the whole line is in.
            }
            answer.flip();
            return StandardCharsets.US_ASCII.decode(answer).toString();
        }
    }

    @Test
    void carriesAConnectionFromTheHostsLoopbackThroughTheSocketToTheTasksPort() throws IOException {
        try (ServerSocketChannel task = server()) {
            final int port = ((InetSocketAddress) task.getLocalAddress()).getPort();
            final Path socket = ownerOnlyDirectory().resolve("relay.sock");
            final ServerSocketChannel host = ServerSocketChannel.open();
            host.bind(new InetSocketAddress(java.net.InetAddress.ofLiteral("127.0.0.1"), 0));
            try (PortRelay inside =
                            new PortRelay(PortRelay.ownerOnly(socket), PortRelay.loopback(port));
                    PortRelay outside =
                            new PortRelay(host, List.of(UnixDomainSocketAddress.of(socket)))) {
                Thread.ofVirtual().start(inside);
                Thread.ofVirtual().start(outside);

                assertThat(ask((InetSocketAddress) outside.address(), "marker"))
                        .isEqualTo("served marker\n");
                assertThat(ask((InetSocketAddress) outside.address(), "again"))
                        .as("each connection is carried on its own")
                        .isEqualTo("served again\n");
            }
        }
    }

    @Test
    void theHalfInTheTaskListensOnASocketFileAndNoPort() throws IOException {
        // Nothing in the task's namespace listens: a process in the task has no address to open a
        // connection on, so the relay carries nothing from the task toward the host.
        final Path socket = ownerOnlyDirectory().resolve("relay.sock");
        try (PortRelay inside =
                new PortRelay(PortRelay.ownerOnly(socket), PortRelay.loopback(8080))) {
            assertThat(inside.address())
                    .isInstanceOf(UnixDomainSocketAddress.class)
                    .isEqualTo(UnixDomainSocketAddress.of(socket));
        }
    }

    @Test
    void refusesASocketDirectoryTheGroupOrOthersCanEnter() throws IOException {
        final Path open = dir.resolve("open");
        Files.createDirectory(
                open,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwxr-x---")));

        assertThatThrownBy(() -> PortRelay.ownerOnly(open.resolve("relay.sock")))
                .isInstanceOf(SupervisorException.class)
                .hasMessageContaining("rwxr-x---")
                .hasMessageContaining("is not this user's alone");
        assertThat(open.resolve("relay.sock")).doesNotExist();
    }

    @Test
    void refusesAPathSomethingIsAlreadyAt() throws IOException {
        final Path socket = ownerOnlyDirectory().resolve("relay.sock");
        Files.writeString(socket, "marker");

        assertThatThrownBy(() -> PortRelay.ownerOnly(socket))
                .isInstanceOf(SupervisorException.class)
                .hasMessageContaining("already at");
    }

    @Test
    void endsAConnectionNothingAnswersAtInsteadOfHolding() throws IOException {
        final Path socket = ownerOnlyDirectory().resolve("nobody.sock");
        final ServerSocketChannel host = ServerSocketChannel.open();
        host.bind(new InetSocketAddress(java.net.InetAddress.ofLiteral("127.0.0.1"), 0));
        try (PortRelay outside = new PortRelay(host, List.of(UnixDomainSocketAddress.of(socket)))) {
            Thread.ofVirtual().start(outside);
            try (java.net.Socket client = new java.net.Socket()) {
                client.connect(outside.address(), 5_000);
                client.setSoTimeout(5_000);
                assertThat(client.getInputStream().read())
                        .as("closed, as a refused connection is")
                        .isEqualTo(-1);
            }
        }
    }

    @Test
    void loopbackNamesBothLoopbackAddressesAndNoWildcard() {
        assertThat(PortRelay.loopback(8080))
                .extracting(address -> ((InetSocketAddress) address).getAddress())
                .allSatisfy(
                        address -> {
                            assertThat(address.isLoopbackAddress()).isTrue();
                            assertThat(address.isAnyLocalAddress()).isFalse();
                        })
                .extracting(java.net.InetAddress::getHostAddress)
                .containsExactly("127.0.0.1", "0:0:0:0:0:0:0:1");
    }

    /** A server that takes each connection and holds it, answering nothing. */
    private static ServerSocketChannel holding(java.util.concurrent.CountDownLatch taken)
            throws IOException {
        final ServerSocketChannel server = ServerSocketChannel.open();
        server.bind(new InetSocketAddress(java.net.InetAddress.ofLiteral("127.0.0.1"), 0));
        final List<SocketChannel> held = new java.util.concurrent.CopyOnWriteArrayList<>();
        Thread.ofVirtual()
                .start(
                        () -> {
                            try (server) {
                                while (true) {
                                    held.add(server.accept());
                                    taken.countDown();
                                }
                            } catch (IOException ex) {
                                // Closed with the test.
                            }
                        });
        return server;
    }

    private static ServerSocketChannel hostListener() throws IOException {
        final ServerSocketChannel host = ServerSocketChannel.open();
        host.bind(new InetSocketAddress(java.net.InetAddress.ofLiteral("127.0.0.1"), 0));
        return host;
    }

    @Test
    void endsAConnectionItCarriesWhenItIsClosed() throws Exception {
        final java.util.concurrent.CountDownLatch taken =
                new java.util.concurrent.CountDownLatch(1);
        try (ServerSocketChannel task = holding(taken);
                java.net.Socket client = new java.net.Socket()) {
            final PortRelay outside =
                    new PortRelay(hostListener(), List.of(task.getLocalAddress()));
            Thread.ofVirtual().start(outside);
            client.connect(outside.address(), 5_000);
            client.setSoTimeout(5_000);
            assertThat(taken.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    .as("the connection reached the task's port")
                    .isTrue();

            outside.close();

            assertThat(client.getInputStream().read())
                    .as("a connection open while the forward closes ends with it")
                    .isEqualTo(-1);
        }
    }

    @Test
    void endsAConnectionBeyondItsBoundAsItArrives() throws Exception {
        final java.util.concurrent.CountDownLatch taken =
                new java.util.concurrent.CountDownLatch(1);
        try (ServerSocketChannel task = holding(taken);
                PortRelay outside =
                        new PortRelay(hostListener(), List.of(task.getLocalAddress()), 1);
                java.net.Socket first = new java.net.Socket();
                java.net.Socket second = new java.net.Socket()) {
            Thread.ofVirtual().start(outside);
            first.connect(outside.address(), 5_000);
            assertThat(taken.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

            second.connect(outside.address(), 5_000);
            second.setSoTimeout(5_000);
            assertThat(second.getInputStream().read())
                    .as("one past the bound is closed as it arrives")
                    .isEqualTo(-1);
            first.setSoTimeout(200);
            assertThatThrownBy(() -> first.getInputStream().read())
                    .as("the first is still carried, waiting for an answer")
                    .isInstanceOf(java.net.SocketTimeoutException.class);
        }
    }
}
