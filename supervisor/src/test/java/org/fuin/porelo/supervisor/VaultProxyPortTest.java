package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Harm where it is wrong: another account of the machine spends the task's credential, or keeps the
 * task's agent from its provider.
 */
@Timeout(60)
class VaultProxyPortTest {

    private static final InetAddress LOOPBACK = InetAddress.ofLiteral("127.0.0.1");

    private static final String TOKEN = "porelo_pt_ownToken";

    /** What the socket tables say of a connection that is not to be served. */
    enum Found {
        ANOTHER_ACCOUNT("4711"),
        NOT_TOLD("unknown"),
        NONE("unknown"),
        TWO("unknown"),
        UNREADABLE("unknown");

        private final String said;

        Found(final String said) {
            this.said = said;
        }
    }

    @TempDir Path dir;

    /** The far ports of connections that are not this account's. */
    private final Set<Integer> others = ConcurrentHashMap.newKeySet();

    private volatile Found found = Found.ANOTHER_ACCOUNT;

    private final List<String> refused = new CopyOnWriteArrayList<>();

    private final List<String> log = new CopyOnWriteArrayList<>();

    /** Every token a request presented. */
    private final List<String> presented = new CopyOnWriteArrayList<>();

    private final List<String> upstreamAsked = new CopyOnWriteArrayList<>();

    /** A request with the task's token is judged once it gets one of these. */
    private final Semaphore judged = new Semaphore(0);

    private volatile boolean judging;

    private final List<AutoCloseable> open = new ArrayList<>();

    private final ExecutorService answering = Executors.newCachedThreadPool();

    private HttpServer upstream;

    private VaultProxy proxy;

    @BeforeEach
    void provider() throws Exception {
        // More may wait than are passed on at once, or the kernel has some try again seconds later.
        upstream = HttpServer.create(new InetSocketAddress(LOOPBACK, 0), 2 * VaultProxy.AT_ONCE);
        upstream.setExecutor(answering);
        upstream.createContext(
                "/",
                exchange -> {
                    upstreamAsked.add(exchange.getRequestHeaders().getFirst("x-api-key"));
                    final byte[] answer = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, answer.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(answer);
                    }
                });
        upstream.start();
    }

    @AfterEach
    void close() throws Exception {
        judged.release(1000);
        for (final AutoCloseable each : open) {
            each.close();
        }
        if (proxy != null) {
            proxy.close();
        }
        upstream.stop(0);
        answering.shutdownNow();
    }

    @ParameterizedTest
    @EnumSource(Found.class)
    void aConnectionThatIsNotThisAccountsIsClosedUnread(final Found what) throws Exception {
        found = what;
        serve(null);

        final Socket other = client(true);

        assertThat(answer(other, TOKEN)).as("what it is answered").isEmpty();
        assertThat(refused)
                .as("what is said of it")
                .containsExactly(
                        "porelo: refused a connection of another account, uid " + what.said);
        assertThat(presented).as("tokens read").isEmpty();
        assertThat(log).as("requests logged").isEmpty();
        assertThat(upstreamAsked).isEmpty();
    }

    @Test
    void thisAccountWithTheTasksTokenIsServed() throws Exception {
        serve(null);

        assertThat(answer(client(false), TOKEN)).startsWith("HTTP/1.1 200").contains("\"ok\"");

        assertThat(upstreamAsked).as("with the real key").containsExactly("the-real-key");
        assertThat(refused).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "porelo_pt_anotherTasks", "porelo_pt_removed"})
    void withoutATokenOfThisTaskNothingIsAskedOfTheProvider(final String token) throws Exception {
        serve(null);

        assertThat(answer(client(false), token)).startsWith("HTTP/1.1 401");

        assertThat(upstreamAsked).isEmpty();
        assertThat(log).as("the refusal").singleElement().asString().contains("-> 401");
        if (!token.isEmpty()) {
            assertThat(log.getFirst()).doesNotContain(token);
        }
    }

    @Test
    void itListensOnOneLoopbackAddressAlone() throws Exception {
        serve(null);

        for (final String address : List.of("127.0.0.2", "::1")) {
            assertThatThrownBy(
                            () -> new Socket(InetAddress.ofLiteral(address), proxy.port()).close())
                    .as(address)
                    .isInstanceOf(SocketException.class);
        }
        assertThatThrownBy(() -> new Socket(LOOPBACK, 1).close())
                .as("what a port nobody listens on answers")
                .isInstanceOf(ConnectException.class);
        assertThat(answer(client(false), TOKEN)).startsWith("HTTP/1.1 200");
    }

    @Test
    void withAPortAndASocketBothAnswer() throws Exception {
        final Path socket = dir.resolve("vault/vault.sock");
        serve(socket);

        assertThat(answer(socket)).as("the socket").startsWith("HTTP/1.1 200");
        assertThat(answer(client(false), TOKEN)).as("the port").startsWith("HTTP/1.1 200");
    }

    @Test
    void anotherAccountsConnectionsTakeNoPlaceOfTheTasksOwn() throws Exception {
        serve(null);
        for (int i = 0; i < VaultProxy.AT_ONCE + 10; i++) {
            client(true);
        }

        assertThat(answer(client(false), TOKEN)).startsWith("HTTP/1.1 200");

        assertThat(refused).hasSize(VaultProxy.AT_ONCE + 10);
    }

    @Test
    void oneMoreThanHavePlacesWaitsUntilOneIsFreeThoseOfTheSocketCounted() throws Exception {
        final Path socket = dir.resolve("vault/vault.sock");
        judging = true;
        serve(socket);
        final CountDownLatch answered = new CountDownLatch(VaultProxy.AT_ONCE);
        for (int i = 0; i < VaultProxy.AT_ONCE; i++) {
            final boolean bySocket = i == 0;
            final Socket client = bySocket ? null : client(false);
            Thread.ofPlatform()
                    .daemon(true)
                    .start(
                            () -> {
                                try {
                                    if (client == null) {
                                        answer(socket);
                                    } else {
                                        answer(client, TOKEN);
                                    }
                                } catch (final IOException ex) {
                                    // Its end is all that counts.
                                } finally {
                                    answered.countDown();
                                }
                            });
        }
        while (presented.size() < VaultProxy.AT_ONCE) {
            Thread.sleep(10);
        }
        final Socket next = client(false);
        next.getOutputStream().write(request(TOKEN));
        next.setSoTimeout(500);
        assertThatThrownBy(() -> next.getInputStream().read())
                .as("neither answered nor closed")
                .isInstanceOf(SocketTimeoutException.class);
        assertThat(presented).as("requests read").hasSize(VaultProxy.AT_ONCE);

        // One of those with a place ends, and only then is the next one's request read.
        judged.release();
        while (presented.size() == VaultProxy.AT_ONCE) {
            Thread.sleep(10);
        }

        judged.release(VaultProxy.AT_ONCE);
        next.setSoTimeout(30_000);
        try {
            assertThat(read(next)).startsWith("HTTP/1.1 200");
        } catch (final SocketTimeoutException ex) {
            throw new AssertionError(
                    "not answered in time: "
                            + presented.size()
                            + " requests read, "
                            + upstreamAsked.size()
                            + " asked of the provider, "
                            + log.size()
                            + " logged as answered",
                    ex);
        }
        assertThat(answered.await(30, TimeUnit.SECONDS)).as("all others end").isTrue();
    }

    private void serve(final Path socket) {
        proxy =
                new VaultProxy(
                        new VaultProxy.Listening(
                                socket,
                                new VaultProxy.Port(
                                        0,
                                        SameAccount.ofThisProcess(
                                                owners(), SameAccount.saying(refused::add)))),
                        "http://127.0.0.1:" + upstream.getAddress().getPort(),
                        token -> {
                            presented.add(token);
                            if (!TOKEN.equals(token)) {
                                return new TokenExchange.Rejected();
                            }
                            if (judging) {
                                judged.acquireUninterruptibly();
                            }
                            return new TokenExchange.Granted("the-real-key");
                        },
                        "x-api-key",
                        "",
                        null,
                        Map.of(),
                        Map.of(),
                        log::add,
                        dir.resolve("no-authorities"),
                        null,
                        LimitFactors.DEFAULT,
                        null,
                        org.fuin.porelo.forge.http.HttpObserver.NONE,
                        McpSpans.NONE);
        Thread.ofPlatform().daemon(true).start(proxy);
    }

    /** This machine's socket tables, with some connections found otherwise. */
    private PeerOwners owners() {
        final PeerOwners tables = new ProcNetTcp();
        return new PeerOwners() {
            @Override
            public List<Owner> owners(final InetSocketAddress peer, final InetSocketAddress local) {
                throw new UnsupportedOperationException("one at a time");
            }

            @Override
            public Map<InetSocketAddress, List<Owner>> owners(
                    final Set<InetSocketAddress> peers, final InetSocketAddress local)
                    throws IOException {
                final Map<InetSocketAddress, List<Owner>> all =
                        new HashMap<>(tables.owners(peers, local));
                for (final InetSocketAddress each : peers) {
                    if (others.contains(each.getPort())) {
                        all.put(each, found(all.getOrDefault(each, List.of())));
                    }
                }
                return all;
            }
        };
    }

    private List<PeerOwners.Owner> found(final List<PeerOwners.Owner> own) throws IOException {
        return switch (found) {
            case ANOTHER_ACCOUNT -> List.of(new PeerOwners.Owner(4711, true));
            case NOT_TOLD -> List.of(new PeerOwners.Owner(0, false));
            case NONE -> List.of();
            case TWO -> List.of(own.getFirst(), new PeerOwners.Owner(4711, true));
            case UNREADABLE -> throw new IOException("the tables do not read");
        };
    }

    private Socket client(final boolean another) throws IOException {
        final Socket client = new Socket();
        open.add(client);
        client.bind(new InetSocketAddress(LOOPBACK, 0));
        if (another) {
            others.add(client.getLocalPort());
        }
        client.connect(new InetSocketAddress(LOOPBACK, proxy.port()));
        client.setSoTimeout(10_000);
        return client;
    }

    private static byte[] request(final String token) {
        return ("GET /v1/models HTTP/1.1\r\nHost: broker\r\n"
                        + (token.isEmpty() ? "" : "x-api-key: " + token + "\r\n")
                        + "\r\n")
                .getBytes(StandardCharsets.US_ASCII);
    }

    /** Sends a request and returns the whole answer, which is empty for a closed connection. */
    private static String answer(final Socket client, final String token) throws IOException {
        try {
            client.getOutputStream().write(request(token));
        } catch (final SocketException ex) {
            // Closed already.
            return "";
        }
        return read(client);
    }

    private static String read(final Socket client) throws IOException {
        try {
            final InputStream in = client.getInputStream();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (final SocketTimeoutException ex) {
            throw ex;
        } catch (final SocketException ex) {
            // Closed unread, which the kernel answers with a reset.
            return "";
        }
    }

    private static String answer(final Path socket) throws IOException {
        try (SocketChannel channel = SocketChannel.open(UnixDomainSocketAddress.of(socket))) {
            channel.write(ByteBuffer.wrap(request(TOKEN)));
            return new String(
                    Channels.newInputStream(channel).readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
