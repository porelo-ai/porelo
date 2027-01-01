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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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
        final List<String> refused = new java.util.concurrent.CopyOnWriteArrayList<>();
        try (ServerSocketChannel task = server()) {
            final int port = ((InetSocketAddress) task.getLocalAddress()).getPort();
            final Path socket = ownerOnlyDirectory().resolve("relay.sock");
            final ServerSocketChannel host = ServerSocketChannel.open();
            host.bind(new InetSocketAddress(java.net.InetAddress.ofLiteral("127.0.0.1"), 0));
            try (PortRelay inside =
                            new PortRelay(PortRelay.ownerOnly(socket), PortRelay.loopback(port));
                    PortRelay outside =
                            new PortRelay(
                                    host,
                                    List.of(UnixDomainSocketAddress.of(socket)),
                                    SameAccount.ofThisProcess(refused::add))) {
                Thread.ofVirtual().start(inside);
                Thread.ofVirtual().start(outside);

                assertThat(ask((InetSocketAddress) outside.address(), "marker"))
                        .isEqualTo("served marker\n");
                assertThat(ask((InetSocketAddress) outside.address(), "again"))
                        .as("each connection is carried on its own")
                        .isEqualTo("served again\n");
            }
            assertThat(refused).as("the account that runs the forward is admitted").isEmpty();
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
        try (PortRelay outside =
                new PortRelay(host, List.of(UnixDomainSocketAddress.of(socket)), everyone())) {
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

    /** Admits every connection: for the tests of what a relay does with one it carries. */
    private static PortRelay.Admission everyone() {
        return client -> true;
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
                    new PortRelay(hostListener(), List.of(task.getLocalAddress()), everyone());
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
    void carriesEachConnectionOnOrdinaryThreadsBothWays() throws Exception {
        // A virtual one waits for the runtime's poller, whose wake-up a native program can lose for
        // good when several connections arrive as it starts.
        try (ServerSocketChannel task = ServerSocketChannel.open()) {
            task.bind(new InetSocketAddress(java.net.InetAddress.ofLiteral("127.0.0.1"), 0));
            final java.util.concurrent.BlockingQueue<Boolean> virtual =
                    new java.util.concurrent.LinkedBlockingQueue<>();
            try (PortRelay relay =
                    new PortRelay(
                            hostListener(),
                            List.of(task.getLocalAddress()),
                            client -> virtual.add(Thread.currentThread().isVirtual()))) {
                Thread.ofPlatform().daemon(true).start(relay);
                try (SocketChannel client =
                                SocketChannel.open((InetSocketAddress) relay.address());
                        SocketChannel served = task.accept()) {
                    // Through in both directions, so both threads run.
                    client.write(ByteBuffer.wrap(new byte[] {1}));
                    assertThat(served.read(ByteBuffer.allocate(1))).isEqualTo(1);
                    served.write(ByteBuffer.wrap(new byte[] {2}));
                    assertThat(client.read(ByteBuffer.allocate(1))).isEqualTo(1);

                    assertThat(virtual.poll(10, java.util.concurrent.TimeUnit.SECONDS)).isFalse();
                    // Only ordinary threads are listed here.
                    assertThat(Thread.getAllStackTraces().keySet())
                            .extracting(Thread::getName)
                            .contains("porelo-port-to", "porelo-port-back");
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"porelo-port-to", "porelo-port-back"})
    void endsAConnectionThatGetsNoThreadAndCarriesTheNext(String missing) throws Exception {
        final java.util.concurrent.atomic.AtomicBoolean none =
                new java.util.concurrent.atomic.AtomicBoolean(true);
        // One slot, so the next connection is carried only when the first gave its own back.
        try (ServerSocketChannel task = server();
                PortRelay relay =
                        new PortRelay(
                                hostListener(),
                                List.of(task.getLocalAddress()),
                                1,
                                everyone(),
                                (name, work) -> {
                                    if (name.equals(missing) && none.getAndSet(false)) {
                                        throw new OutOfMemoryError(
                                                "unable to create native thread");
                                    }
                                    Thread.ofPlatform().name(name).daemon(true).start(work);
                                })) {
            final InetSocketAddress address = (InetSocketAddress) relay.address();
            Thread.ofPlatform().daemon(true).start(relay);
            try (java.net.Socket first = new java.net.Socket()) {
                first.connect(address, 5_000);
                first.setSoTimeout(5_000);
                assertThat(first.getInputStream().read())
                        .as("it ends as a refused one does")
                        .isEqualTo(-1);
            }

            String next = "";
            final long until = System.nanoTime() + java.time.Duration.ofSeconds(10).toNanos();
            while (!next.equals("served next\n") && System.nanoTime() < until) {
                // Its slot is given back a moment after its end is seen.
                try (java.net.Socket again = new java.net.Socket()) {
                    again.connect(address, 5_000);
                    again.setSoTimeout(5_000);
                    again.getOutputStream().write("next\n".getBytes(StandardCharsets.US_ASCII));
                    next =
                            new String(
                                    again.getInputStream().readAllBytes(),
                                    StandardCharsets.US_ASCII);
                } catch (IOException ex) {
                    next = "";
                }
            }
            assertThat(next).isEqualTo("served next\n");
        }
    }

    @Test
    void endsAConnectionBeyondItsBoundAsItArrives() throws Exception {
        final java.util.concurrent.CountDownLatch taken =
                new java.util.concurrent.CountDownLatch(1);
        try (ServerSocketChannel task = holding(taken);
                PortRelay outside =
                        new PortRelay(
                                hostListener(), List.of(task.getLocalAddress()), 1, everyone());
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

    @Test
    void refusesARelayOnAPortWithoutACheckOfWhoConnects() throws IOException {
        try (ServerSocketChannel host = hostListener()) {
            assertThatThrownBy(
                            () ->
                                    new PortRelay(
                                            host,
                                            List.of(
                                                    UnixDomainSocketAddress.of(
                                                            dir.resolve("relay.sock")))))
                    .as("every account reaches a port, so a relay on one needs an admission")
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("every account");
            assertThat(host.isOpen())
                    .as("the listener no relay takes is closed, not left listening")
                    .isFalse();
        }
    }

    @Test
    void refusesAndClosesAListenerThatIsNotBound() throws IOException {
        try (ServerSocketChannel unbound =
                ServerSocketChannel.open(java.net.StandardProtocolFamily.UNIX)) {
            assertThatThrownBy(
                            () ->
                                    new PortRelay(
                                            unbound,
                                            List.of(
                                                    UnixDomainSocketAddress.of(
                                                            dir.resolve("relay.sock")))))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("not bound");
            assertThat(unbound.isOpen()).isFalse();
        }
    }

    @Test
    void closesARefusedConnectionBeforeAnythingReachesTheTask() throws Exception {
        final java.util.concurrent.CountDownLatch taken =
                new java.util.concurrent.CountDownLatch(1);
        try (ServerSocketChannel task = holding(taken);
                PortRelay outside =
                        new PortRelay(
                                hostListener(), List.of(task.getLocalAddress()), client -> false);
                java.net.Socket client = new java.net.Socket()) {
            Thread.ofVirtual().start(outside);
            client.connect(outside.address(), 5_000);
            client.setSoTimeout(5_000);
            assertThat(client.getInputStream().read()).as("closed at once").isEqualTo(-1);
            assertThat(taken.await(500, java.util.concurrent.TimeUnit.MILLISECONDS))
                    .as("no connection reached the task's port")
                    .isFalse();
        }
    }

    @Test
    void closesTheConnectionWhenTheCheckOfWhoConnectsFails() throws Exception {
        final java.util.concurrent.CountDownLatch taken =
                new java.util.concurrent.CountDownLatch(1);
        final PortRelay.Admission failing =
                client -> {
                    throw new IllegalStateException("marker");
                };
        try (ServerSocketChannel task = holding(taken);
                PortRelay outside =
                        new PortRelay(hostListener(), List.of(task.getLocalAddress()), failing);
                java.net.Socket client = new java.net.Socket()) {
            Thread.ofVirtual().start(outside);
            client.connect(outside.address(), 5_000);
            client.setSoTimeout(5_000);

            assertThat(client.getInputStream().read())
                    .as("a check that fails refuses, never lets through")
                    .isEqualTo(-1);
            assertThat(taken.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)).isFalse();
        }
    }

    @Test
    void admitsTheAccountThatRunsItOnIpv4AndIpv6Loopback() throws Exception {
        // Live: the kernel's own socket tables name this process's account as the far end's
        // owner, for a client of each family, an IPv6 one to 127.0.0.1 (mapped) included.
        final List<String> refused = new java.util.concurrent.CopyOnWriteArrayList<>();
        final List<java.net.InetAddress> loopbacks = new java.util.ArrayList<>();
        loopbacks.add(java.net.InetAddress.ofLiteral("127.0.0.1"));
        if (java.net.NetworkInterface.getByInetAddress(java.net.InetAddress.ofLiteral("::1"))
                != null) {
            loopbacks.add(java.net.InetAddress.ofLiteral("::1"));
        }
        try (ServerSocketChannel task = server()) {
            for (final java.net.InetAddress loopback : loopbacks) {
                final ServerSocketChannel host =
                        ServerSocketChannel.open(
                                loopback instanceof java.net.Inet6Address
                                        ? java.net.StandardProtocolFamily.INET6
                                        : java.net.StandardProtocolFamily.INET);
                host.bind(new InetSocketAddress(loopback, 0));
                try (PortRelay outside =
                        new PortRelay(
                                host,
                                List.of(task.getLocalAddress()),
                                SameAccount.ofThisProcess(refused::add))) {
                    Thread.ofVirtual().start(outside);
                    final InetSocketAddress address = (InetSocketAddress) outside.address();
                    assertThat(ask(address, "marker"))
                            .as("served on %s", loopback)
                            .isEqualTo("served marker\n");
                    if (loopback instanceof java.net.Inet4Address) {
                        assertThat(askFrom(java.net.StandardProtocolFamily.INET, address, "plain"))
                                .as("an IPv4 socket's client, found in the IPv4 table")
                                .isEqualTo("served plain\n");
                    }
                    if (loopbacks.size() > 1) {
                        assertThat(askFrom(java.net.StandardProtocolFamily.INET6, address, "six"))
                                .as(
                                        "an IPv6 socket's client on %s, found in the IPv6 table",
                                        loopback)
                                .isEqualTo("served six\n");
                    }
                }
            }
        }
        assertThat(refused).isEmpty();
    }

    private static String askFrom(
            java.net.ProtocolFamily family, InetSocketAddress address, String what)
            throws IOException {
        try (SocketChannel client = SocketChannel.open(family)) {
            client.connect(address);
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

    /** A far side that counts what it opens: each end says nothing until it is closed. */
    private static final class Silent implements PortRelay.FarSide {

        private final java.util.concurrent.atomic.AtomicInteger opened =
                new java.util.concurrent.atomic.AtomicInteger();

        private final java.util.concurrent.Semaphore arrived =
                new java.util.concurrent.Semaphore(0);

        @Override
        public PortRelay.FarEnd open() {
            opened.incrementAndGet();
            arrived.release();
            final java.util.concurrent.CountDownLatch over =
                    new java.util.concurrent.CountDownLatch(1);
            return new PortRelay.FarEnd() {

                @Override
                public int read(ByteBuffer into) throws IOException {
                    try {
                        over.await();
                    } catch (InterruptedException ex) {
                        throw new IOException(ex);
                    }
                    return -1;
                }

                @Override
                public int write(ByteBuffer from) {
                    final int all = from.remaining();
                    from.position(from.limit());
                    return all;
                }

                @Override
                public void shutdownOutput() {
                    over.countDown();
                }

                @Override
                public boolean isOpen() {
                    return over.getCount() > 0;
                }

                @Override
                public void close() {
                    over.countDown();
                }
            };
        }
    }

    // Harm: another account of the machine starts programs in the task by connecting.
    @Test
    void opensNoFarEndForARefusedConnection() throws Exception {
        final Silent far = new Silent();
        try (PortRelay relay =
                        PortRelay.sharing(List.of(hostListener()), far, client -> false)
                                .getFirst();
                java.net.Socket client = new java.net.Socket()) {
            Thread.ofPlatform().daemon(true).start(relay);
            client.connect(relay.address(), 5_000);
            client.setSoTimeout(5_000);

            assertThat(client.getInputStream().read()).isEqualTo(-1);
            assertThat(far.opened).hasValue(0);
        }
    }

    // Harm: a page opened on both loopback addresses starts twice the programs a task may have.
    @Test
    void twoListenersShareOneBoundAndASlotComesBack() throws Exception {
        final Silent far = new Silent();
        final List<PortRelay> relays =
                PortRelay.sharing(List.of(hostListener(), hostListener()), far, 1, everyone());
        try (PortRelay one = relays.getFirst();
                PortRelay other = relays.getLast()) {
            Thread.ofPlatform().daemon(true).start(one);
            Thread.ofPlatform().daemon(true).start(other);
            try (java.net.Socket first = new java.net.Socket();
                    java.net.Socket second = new java.net.Socket()) {
                first.connect(one.address(), 5_000);
                assertThat(far.arrived.tryAcquire(5, java.util.concurrent.TimeUnit.SECONDS))
                        .isTrue();

                second.connect(other.address(), 5_000);
                second.setSoTimeout(5_000);
                assertThat(second.getInputStream().read())
                        .as("one past the shared bound is closed as it arrives")
                        .isEqualTo(-1);
                assertThat(far.opened).hasValue(1);
            }

            boolean carried = false;
            final long until = System.nanoTime() + java.time.Duration.ofSeconds(10).toNanos();
            while (!carried && System.nanoTime() < until) {
                // The slot is given back a moment after the first connection's end.
                try (java.net.Socket next = new java.net.Socket()) {
                    next.connect(other.address(), 5_000);
                    carried =
                            far.arrived.tryAcquire(200, java.util.concurrent.TimeUnit.MILLISECONDS);
                }
            }
            assertThat(carried).as("the other listener has the slot now").isTrue();
        }
    }

    // Harm: clients that keep their side open hold every slot for programs that ended long ago.
    @Test
    void aFarEndThatIsGoneOnceSilentGivesItsSlotBackThoughTheClientStaysOpen() throws Exception {
        final java.util.concurrent.Semaphore opened = new java.util.concurrent.Semaphore(0);
        final PortRelay.FarSide gone =
                () -> {
                    opened.release();
                    return new GoneAtOnce();
                };
        try (PortRelay relay =
                        PortRelay.sharing(List.of(hostListener()), gone, 1, everyone()).getFirst();
                java.net.Socket idle = new java.net.Socket()) {
            Thread.ofPlatform().daemon(true).start(relay);
            idle.connect(relay.address(), 5_000);
            assertThat(opened.tryAcquire(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

            boolean carried = false;
            final long until = System.nanoTime() + java.time.Duration.ofSeconds(5).toNanos();
            while (!carried && System.nanoTime() < until) {
                try (java.net.Socket next = new java.net.Socket()) {
                    next.connect(relay.address(), 5_000);
                    carried = opened.tryAcquire(200, java.util.concurrent.TimeUnit.MILLISECONDS);
                }
            }
            assertThat(carried).isTrue();
        }
    }

    /** A program that ended at once. */
    private static final class GoneAtOnce implements PortRelay.FarEnd {

        @Override
        public int read(ByteBuffer into) {
            return -1;
        }

        @Override
        public int write(ByteBuffer from) throws IOException {
            throw new IOException("gone");
        }

        @Override
        public void shutdownOutput() {
            // Gone already.
        }

        @Override
        public boolean goneOnceSilent() {
            return true;
        }

        @Override
        public boolean isOpen() {
            return false;
        }

        @Override
        public void close() {
            // Gone already.
        }
    }
}
