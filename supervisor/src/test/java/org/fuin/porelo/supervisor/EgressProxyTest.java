package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Harm where it is wrong: a task reaches a host nobody allowed or a service of this host, passes a
 * second request behind the first, or a build hangs or reads a cut answer as a whole one.
 */
class EgressProxyTest {

    private static final String ALLOWED = "a.example.org";

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 0);

    private static final String ANSWER = "HTTP/1.1 200 OK\r\nConnection: close\r\n\r\nmarker";

    @TempDir Path dir;

    private final List<String> log = new CopyOnWriteArrayList<>();

    private final Map<String, List<InetAddress>> addresses = new ConcurrentHashMap<>();

    private final List<HostAddresses.Own> own = new CopyOnWriteArrayList<>();

    /** Where the proxy asked to be connected. */
    private final List<InetSocketAddress> connected = new CopyOnWriteArrayList<>();

    private final List<AutoCloseable> closing = new ArrayList<>();

    private volatile boolean admitted = true;

    private ServerSocket server;

    private EgressProxy proxy;

    private InetSocketAddress address;

    /** Stands for every address outside: whatever is connected to comes to the test's server. */
    private final EgressProxy.Network network =
            new EgressProxy.Network() {
                @Override
                public List<InetAddress> addresses(final String name) throws IOException {
                    final List<InetAddress> found = addresses.get(name);
                    if (found == null) {
                        throw new java.net.UnknownHostException(name);
                    }
                    return found;
                }

                @Override
                public Collection<HostAddresses.Own> own() {
                    return own;
                }

                @Override
                public void connect(
                        final SocketChannel channel,
                        final InetSocketAddress to,
                        final Duration within)
                        throws IOException {
                    connected.add(to);
                    if (to.getAddress().getHostAddress().equals("203.0.113.99")) {
                        throw new java.net.ConnectException("marker refused");
                    }
                    channel.connect(server.getLocalSocketAddress());
                }
            };

    @BeforeEach
    void names() {
        addresses.put(ALLOWED, List.of(InetAddress.ofLiteral("203.0.113.5")));
        addresses.put("b.example.org", List.of(InetAddress.ofLiteral("203.0.113.5")));
    }

    @AfterEach
    void close() throws Exception {
        if (proxy != null) {
            proxy.close();
        }
        for (final AutoCloseable each : closing) {
            each.close();
        }
    }

    private void serve(final EgressProxy.Speaks speaks, final int connections) throws Exception {
        serve(
                speaks,
                connections,
                new EgressProxy.Waits(
                        Duration.ofMillis(700),
                        Duration.ofSeconds(5),
                        Duration.ofSeconds(20),
                        Duration.ofSeconds(20),
                        Duration.ofMillis(500)));
    }

    private void serve(
            final EgressProxy.Speaks speaks, final int connections, final EgressProxy.Waits waits)
            throws Exception {
        if (server == null) {
            server = new ServerSocket(0, 50, ANY_PORT.getAddress());
            closing.add(server);
        }
        final ServerSocketChannel listener = ServerSocketChannel.open().bind(ANY_PORT);
        address = (InetSocketAddress) listener.getLocalAddress();
        final TaskNames names =
                new TaskNames() {
                    @Override
                    public boolean reaches(final String name) {
                        return name.equals(ALLOWED) || name.equals("localhost");
                    }

                    @Override
                    public boolean hostService(final String name) {
                        return false;
                    }
                };
        proxy =
                new EgressProxy(
                        listener,
                        speaks,
                        names,
                        client -> admitted,
                        new TaskLog(log::add, Clock.systemUTC()),
                        waits,
                        network,
                        connections);
        Thread.ofPlatform().daemon(true).start(proxy);
    }

    private Socket client() throws IOException {
        final Socket client = new Socket(address.getAddress(), address.getPort());
        client.setSoTimeout(10_000);
        closing.add(client);
        return client;
    }

    private static void send(final Socket to, final String text) throws IOException {
        to.getOutputStream().write(text.getBytes(StandardCharsets.ISO_8859_1));
        to.getOutputStream().flush();
    }

    /** Reads to the end, which a reset is too. */
    private static String rest(final Socket from) throws IOException {
        final StringBuilder read = new StringBuilder();
        final InputStream in = from.getInputStream();
        try {
            for (int each = in.read(); each >= 0; each = in.read()) {
                read.append((char) each);
            }
        } catch (final SocketException ex) {
            read.append("(reset)");
        }
        return read.toString();
    }

    private static String until(final Socket from, final String end) throws IOException {
        final StringBuilder read = new StringBuilder();
        while (read.indexOf(end) < 0) {
            final int each = from.getInputStream().read();
            if (each < 0) {
                break;
            }
            read.append((char) each);
        }
        return read.toString();
    }

    private Socket arrived() throws IOException {
        server.setSoTimeout(5000);
        final Socket arrived = server.accept();
        arrived.setSoTimeout(10_000);
        closing.add(arrived);
        return arrived;
    }

    private static void eventually(final String what, final BooleanSupplier holds)
            throws InterruptedException {
        for (int i = 0; i < 200 && !holds.getAsBoolean(); i++) {
            Thread.sleep(25);
        }
        assertThat(holds.getAsBoolean()).as(what).isTrue();
    }

    private void refused(final String why) throws InterruptedException {
        eventually(
                "the log says '" + why + "': " + log,
                () -> log.stream().anyMatch(line -> line.contains(why)));
        assertThat(connected).as("connected to").isEmpty();
    }

    private static byte[] hello(final String name) {
        return ClientHelloTest.record(
                ClientHelloTest.hello(ClientHelloTest.names(ClientHelloTest.entry(name))));
    }

    // TLS

    @Test
    void aDeclaredNameReachesItsServerWithTheServersOwnCertificate() throws Exception {
        final SSLContext tls = certified();
        server = tls.getServerSocketFactory().createServerSocket(0, 50, ANY_PORT.getAddress());
        closing.add(server);
        serve(EgressProxy.Speaks.TLS, 5);
        final Thread answering =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try (Socket arrived = arrived()) {
                                        arrived.getOutputStream()
                                                .write(until(arrived, "\n").getBytes());
                                    } catch (final IOException ex) {
                                        throw new java.io.UncheckedIOException(ex);
                                    }
                                });

        final SSLSocket client =
                (SSLSocket)
                        tls.getSocketFactory()
                                .createSocket(client(), ALLOWED, address.getPort(), true);
        final SSLParameters asked = client.getSSLParameters();
        asked.setServerNames(List.of(new SNIHostName(ALLOWED)));
        asked.setEndpointIdentificationAlgorithm("HTTPS");
        client.setSSLParameters(asked);
        send(client, "marker\n");

        assertThat(rest(client)).isEqualTo("marker\n");
        answering.join();
        assertThat(connected)
                .containsExactly(new InetSocketAddress(InetAddress.ofLiteral("203.0.113.5"), 443));
        assertThat(log)
                .singleElement()
                .asString()
                .matches("[-0-9]+T[:0-9]+Z tls a\\.example\\.org allowed: 203\\.0\\.113\\.5");
    }

    @Test
    void anUndeclaredNameAtAnAllowedServersAddressIsClosed() throws Exception {
        serve(EgressProxy.Speaks.TLS, 5);
        final Socket client = client();
        client.getOutputStream().write(hello("b.example.org"));

        assertThat(rest(client)).as("answered").isIn("", "(reset)");
        refused("tls b.example.org refused: the task may not reach this name");
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "::1", "169.254.169.254", "198.51.100.7", "0.0.0.0"})
    void aNameThatLeadsBackToThisHostIsNeverConnectedTo(final String leads) throws Exception {
        own.add(HostAddresses.Own.of(InetAddress.ofLiteral("198.51.100.7")));
        addresses.put(ALLOWED, List.of(InetAddress.ofLiteral(leads)));
        serve(EgressProxy.Speaks.TLS, 5);
        final Socket client = client();
        client.getOutputStream().write(hello(ALLOWED));

        assertThat(rest(client)).as("answered").isIn("", "(reset)");
        refused("tls a.example.org refused: its address ");
    }

    @Test
    void aRefusedAddressIsSkippedAndOneThatDoesNotAnswerIsNotTheLast() throws Exception {
        addresses.put(
                ALLOWED,
                List.of(
                        InetAddress.ofLiteral("127.0.0.1"),
                        InetAddress.ofLiteral("203.0.113.99"),
                        InetAddress.ofLiteral("203.0.113.6")));
        serve(EgressProxy.Speaks.TLS, 5);
        client().getOutputStream().write(hello(ALLOWED));

        assertThat(arrived().getInputStream().readNBytes(hello(ALLOWED).length))
                .as("the first message, as it came")
                .isEqualTo(hello(ALLOWED));
        assertThat(connected)
                .extracting(to -> to.getAddress().getHostAddress())
                .containsExactly("203.0.113.99", "203.0.113.6");
    }

    @Test
    void whatThisHostSaysOfAFailedLookupOrConnectIsInTheLog() throws Exception {
        addresses.remove(ALLOWED);
        serve(EgressProxy.Speaks.TLS, 5);
        client().getOutputStream().write(hello(ALLOWED));
        refused("failed: java.net.UnknownHostException: a.example.org");

        addresses.put(ALLOWED, List.of(InetAddress.ofLiteral("203.0.113.99")));
        client().getOutputStream().write(hello(ALLOWED));
        eventually(
                "the refusal's own words: " + log,
                () -> log.stream().anyMatch(line -> line.endsWith("marker refused")));
    }

    @Test
    void aConnectionThatSendsNothingOrTooSlowlyIsClosedInTime() throws Exception {
        serve(EgressProxy.Speaks.TLS, 5);
        final Socket silent = client();
        final Socket slow = client();
        final long since = System.nanoTime();
        final Thread dripping =
                Thread.ofVirtual()
                        .start(
                                () -> {
                                    try {
                                        for (final byte each : hello(ALLOWED)) {
                                            slow.getOutputStream().write(each);
                                            Thread.sleep(100);
                                        }
                                    } catch (final IOException | InterruptedException ex) {
                                        // Closed, as it is to be.
                                    }
                                });

        assertThat(rest(silent)).isIn("", "(reset)");
        assertThat(rest(slow)).isIn("", "(reset)");
        assertThat(Duration.ofNanos(System.nanoTime() - since)).isLessThan(Duration.ofSeconds(4));
        dripping.join();
        refused("tls - refused: no whole first message within");
        assertThat(log).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "::1"})
    void anAddressAsNameIsClosedAndSaid(final String name) throws Exception {
        serve(EgressProxy.Speaks.TLS, 5);
        final Socket client = client();
        client.getOutputStream().write(hello(name));

        assertThat(rest(client)).isIn("", "(reset)");
        refused("tls - refused: the server it names is no host name");
    }

    @Test
    void aConnectionOfAnotherAccountIsClosed() throws Exception {
        admitted = false;
        serve(EgressProxy.Speaks.TLS, 5);
        final Socket client = client();
        client.getOutputStream().write(hello(ALLOWED));

        assertThat(rest(client)).isIn("", "(reset)");
        assertThat(connected).isEmpty();
    }

    @Test
    void oneSideThatEndedStillReceivesAndNothingIsLeftAfterBoth() throws Exception {
        serve(EgressProxy.Speaks.TLS, 1);
        final Socket client = client();
        client.getOutputStream().write(hello(ALLOWED));
        final Socket there = arrived();
        there.getInputStream().readNBytes(hello(ALLOWED).length);
        client.shutdownOutput();
        assertThat(there.getInputStream().read()).as("the client's end").isEqualTo(-1);
        send(there, "marker");
        there.close();
        assertThat(rest(client)).isEqualTo("marker");

        // Only one connection is carried at once, so a second shows that the first is gone.
        eventually(
                "its place is free",
                () -> {
                    try {
                        final Socket next = client();
                        next.getOutputStream().write(hello(ALLOWED));
                        Thread.sleep(50);
                        return connected.size() == 2;
                    } catch (final IOException | InterruptedException ex) {
                        return false;
                    }
                });
    }

    @Test
    void oneMoreThanItCarriesIsClosed() throws Exception {
        serve(EgressProxy.Speaks.TLS, 1);
        client().getOutputStream().write(hello(ALLOWED));
        arrived();

        assertThat(rest(client())).isIn("", "(reset)");
        eventually(
                "said", () -> log.stream().anyMatch(line -> line.contains("too many connections")));
    }

    @Test
    void aConnectionThatCarriesNothingAnyMoreEndsInTime() throws Exception {
        serve(
                EgressProxy.Speaks.TLS,
                1,
                new EgressProxy.Waits(
                        Duration.ofMillis(500),
                        Duration.ofSeconds(5),
                        Duration.ofMillis(500),
                        Duration.ofMillis(500),
                        Duration.ofMillis(500)));
        final Socket client = client();
        client.getOutputStream().write(hello(ALLOWED));
        final Socket there = arrived();

        assertThat(rest(client)).as("no clean end").isEqualTo("(reset)");
        there.getInputStream().readNBytes(hello(ALLOWED).length);
        assertThat(there.getInputStream().read()).isEqualTo(-1);
        eventually(
                "said",
                () -> log.stream().anyMatch(line -> line.contains("ended: nothing was carried")));
    }

    @Test
    void closingItEndsWhatItCarries() throws Exception {
        serve(EgressProxy.Speaks.TLS, 5);
        final Socket client = client();
        client.getOutputStream().write(hello(ALLOWED));
        arrived();

        proxy.close();

        assertThat(rest(client)).isEqualTo("(reset)");
    }

    // Plain HTTP

    /** Sends a request, and returns what reached the server until the proxy sent no more. */
    private String passed(final String request, final int bodyBytes) throws Exception {
        final Socket client = client();
        send(client, request);
        final Socket there = arrived();
        final String head = until(there, "\r\n\r\n");
        final String body =
                new String(
                        there.getInputStream().readNBytes(bodyBytes), StandardCharsets.ISO_8859_1);
        send(there, ANSWER);
        there.shutdownOutput();
        assertThat(rest(client)).as("the whole answer").isEqualTo(ANSWER);
        client.close();
        return head + body + rest(there);
    }

    @Test
    void aRequestIsPassedOnAloneAndAsksTheServerToClose() throws Exception {
        serve(EgressProxy.Speaks.HTTP, 5);

        assertThat(
                        passed(
                                "GET /x?y HTTP/1.1\r\nHost: A.example.org:80\r\n"
                                        + "Connection: keep-alive\r\nAccept: */*\r\n\r\n",
                                0))
                .isEqualTo(
                        "GET /x?y HTTP/1.1\r\nHost: A.example.org:80\r\nAccept: */*\r\n"
                                + "Connection: close\r\n\r\n");
        assertThat(connected.getFirst().getPort()).isEqualTo(80);
    }

    @Test
    void eachOfSeveralRequestsOfCurlArrivesOverAConnectionOfItsOwn() throws Exception {
        final Path curl = Path.of("/usr/bin/curl");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isExecutable(curl), "no curl here");
        serve(EgressProxy.Speaks.HTTP, 5);
        final AtomicInteger connections = new AtomicInteger();
        final Thread answering =
                Thread.ofPlatform().daemon(true).start(() -> keepAlive(connections));

        final ProcessBuilder start =
                new ProcessBuilder(
                                curl.toString(),
                                "-q",
                                "--silent",
                                "--show-error",
                                "--max-time",
                                "10",
                                "--connect-to",
                                "::127.0.0.1:" + address.getPort(),
                                "http://" + ALLOWED + "/1",
                                "http://" + ALLOWED + "/2",
                                "http://" + ALLOWED + "/3")
                        .redirectErrorStream(true);
        start.environment().keySet().removeIf(name -> name.toLowerCase().endsWith("_proxy"));
        final Process process = start.start();
        final String said =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertThat(said).isEqualTo("/1 /2 /3 ");
        assertThat(process.waitFor()).isZero();
        assertThat(connections).hasValue(3);
        server.close();
        answering.join();
    }

    /** Answers as a server does that keeps a connection open unless it is asked to close it. */
    private void keepAlive(final AtomicInteger connections) {
        try {
            while (true) {
                try (Socket arrived = server.accept()) {
                    connections.incrementAndGet();
                    String head = until(arrived, "\r\n\r\n");
                    while (!head.isEmpty()) {
                        final String body = head.split(" ")[1] + " ";
                        final boolean close = head.contains("\r\nConnection: close\r\n");
                        send(
                                arrived,
                                "HTTP/1.1 200 OK\r\nContent-Length: "
                                        + body.length()
                                        + (close ? "\r\nConnection: close" : "")
                                        + "\r\n\r\n"
                                        + body);
                        head = close ? "" : until(arrived, "\r\n\r\n");
                    }
                }
            }
        } catch (final IOException ex) {
            // The test is over.
        }
    }

    @Test
    void aRequestThatAsksForAnUpgradeIsPassedOnWithoutAsking() throws Exception {
        serve(EgressProxy.Speaks.HTTP, 5);

        assertThat(
                        passed(
                                "GET / HTTP/1.1\r\nHost: a.example.org\r\nUpgrade: h2c\r\n"
                                        + "connection: Upgrade ,\tHTTP2-Settings\r\n"
                                        + "HTTP2-Settings: AAMAAABk\r\nX-One: 1\r\n"
                                        + "X-Two: 2\r\nX-Three: 3\r\nConnection:,, x-TWO , X-One\r\n\r\n",
                                0))
                .isEqualTo(
                        "GET / HTTP/1.1\r\nHost: a.example.org\r\nX-Three: 3\r\n"
                                + "Connection: close\r\n\r\n");
        assertThat(
                        passed(
                                "GET / HTTP/1.1\r\nHost: a.example.org\r\n"
                                        + "Upgrade: websocket\r\nHTTP2-Settings: x\r\n\r\n",
                                0))
                .as("named by no Connection header")
                .isEqualTo(
                        "GET / HTTP/1.1\r\nHost: a.example.org\r\n" + "Connection: close\r\n\r\n");
    }

    /** Has the server answer one request, in pieces, and returns what the client got. */
    private String answered(final String... pieces) throws Exception {
        final Socket client = client();
        send(client, "GET / HTTP/1.1\r\nHost: a.example.org\r\n\r\n");
        final Socket there = arrived();
        until(there, "\r\n\r\n");
        there.setTcpNoDelay(true);
        try {
            for (final String piece : pieces) {
                send(there, piece);
                Thread.sleep(2);
            }
            there.shutdownOutput();
        } catch (final IOException ex) {
            // Closed by the proxy, which the caller asserts.
        }
        return rest(client);
    }

    @Test
    void anAnswerThatChangesTheProtocolIsNeverCarried() throws Exception {
        serve(EgressProxy.Speaks.HTTP, 5);
        final String changed = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: x\r\n\r\nmarker";

        assertThat(answered(changed)).isIn("", "(reset)");
        eventually(
                "said",
                () ->
                        log.stream()
                                .anyMatch(
                                        line ->
                                                line.endsWith(
                                                        " ended: the server changes to another"
                                                                + " protocol")));
        assertThat(answered(changed.split("(?<=.)"))).as("byte by byte").isIn("", "(reset)");
        assertThat(answered("HTTP/1.1 103 Early Hints\r\n\r\n" + changed))
                .as("behind another head")
                .doesNotContain("101")
                .doesNotContain("marker");
    }

    @Test
    void headsBeforeTheFinalOneAreCarriedOneAfterTheOther() throws Exception {
        serve(EgressProxy.Speaks.HTTP, 5);
        final String hints = "HTTP/1.1 103 Early Hints\r\nLink: x\r\n\r\n";

        assertThat(answered(hints + hints + ANSWER)).isEqualTo(hints + hints + ANSWER);
        assertThat(answered((hints + ANSWER).split("(?<=.)"))).isEqualTo(hints + ANSWER);
        assertThat(answered(ANSWER + "HTTP/1.1 101 x\r\n\r\n"))
                .as("what follows the final head is its body")
                .isEqualTo(ANSWER + "HTTP/1.1 101 x\r\n\r\n");
        assertThat(answered("HTTP/1.0 200\nX: y\n\nmarker"))
                .as("lines of an old server")
                .isEqualTo("HTTP/1.0 200\nX: y\n\nmarker");
        assertThat(answered()).as("a server that ends without a word").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "marker\r\n\r\n",
                "HTTP/2 200\r\n\r\n",
                "HTTP/1.1 0101 x\r\n\r\n",
                "HTTP/1.1  101 x\r\n\r\n",
                "\r\nHTTP/1.1 101 x\r\n\r\n",
                "HTTP/1.1 200 x\rHTTP/1.1 101 x\r\n\r\n",
                "HTTP/1.1 100 x\r\nmarker\r\n\r\n",
                "HTTP/1.1 200 x\r\nX: y\r\n"
            })
    void anAnswerWhoseHeadDoesNotReadIsNotCarried(final String answer) throws Exception {
        serve(EgressProxy.Speaks.HTTP, 5);

        assertThat(answered(answer)).isIn("", "(reset)");
        eventually(
                "said",
                () ->
                        log.stream()
                                .anyMatch(
                                        line ->
                                                line.contains(
                                                        " ended: the head of the server's answer"
                                                                + " does not read")));
    }

    @Test
    void anAnswerWhoseHeadIsTooLargeIsNotCarried() throws Exception {
        serve(EgressProxy.Speaks.HTTP, 5);

        assertThat(answered("HTTP/1.1 200 x\r\n" + "X: y\r\n".repeat(11_000) + "\r\n"))
                .isIn("", "(reset)");
        eventually(
                "said",
                () -> log.stream().anyMatch(line -> line.contains("answer is larger than 64 KiB")));
    }

    private static EgressProxy.Waits waits(final int idle, final int half) {
        return new EgressProxy.Waits(
                Duration.ofMillis(500),
                Duration.ofSeconds(5),
                Duration.ofMillis(idle),
                Duration.ofMillis(half),
                Duration.ofMillis(500));
    }

    @Test
    void anAnswerWhoseHeadNeverEndsIsEndedInTime() throws Exception {
        serve(EgressProxy.Speaks.HTTP, 5, waits(700, 700));
        final Socket client = client();
        send(client, "GET / HTTP/1.1\r\nHost: a.example.org\r\n\r\n");
        final Socket there = arrived();
        send(there, "HTTP/1.1 200 OK\r\n");

        assertThat(rest(client)).isEqualTo("(reset)");
        eventually(
                "said",
                () -> log.stream().anyMatch(line -> line.contains("ended: nothing was carried")));
    }

    @Test
    void aClientThatEndedAfterItsRequestIsGivenTheShorterLimit() throws Exception {
        serve(EgressProxy.Speaks.HTTP, 5, waits(60_000, 700));
        final Socket client = client();
        client.setSoTimeout(5000);
        send(client, "GET / HTTP/1.1\r\nHost: a.example.org\r\n\r\n");
        final Socket there = arrived();
        until(there, "\r\n\r\n");
        client.shutdownOutput();

        assertThat(ended(client)).as("ended within its limit").isTrue();
    }

    private static boolean ended(final Socket client) throws IOException {
        try {
            rest(client);
            return true;
        } catch (final java.net.SocketTimeoutException ex) {
            return false;
        }
    }

    @Test
    void javasOwnClientAtItsDefaultsGetsAndPosts() throws Exception {
        addresses.put("localhost", List.of(InetAddress.ofLiteral("203.0.113.5")));
        serve(EgressProxy.Speaks.HTTP, 5);
        final List<String> bodies = new CopyOnWriteArrayList<>();
        final Thread answering =
                Thread.ofPlatform()
                        .daemon(true)
                        .start(
                                () -> {
                                    try {
                                        for (int i = 0; i < 2; i++) {
                                            final Socket there = arrived();
                                            final String head = until(there, "\r\n\r\n");
                                            bodies.add(
                                                    head.startsWith("POST")
                                                            ? new String(
                                                                    there.getInputStream()
                                                                            .readNBytes(5))
                                                            : "");
                                            send(there, ANSWER);
                                            there.shutdownOutput();
                                        }
                                    } catch (final IOException ex) {
                                        bodies.add(ex.toString());
                                    }
                                });
        final URI to = URI.create("http://localhost:" + address.getPort() + "/");
        final List<String> got = new ArrayList<>();
        try (HttpClient java = HttpClient.newHttpClient()) {
            for (final HttpRequest request :
                    List.of(
                            HttpRequest.newBuilder(to).build(),
                            HttpRequest.newBuilder(to)
                                    .POST(HttpRequest.BodyPublishers.ofString("01234"))
                                    .build())) {
                try {
                    got.add(java.send(request, HttpResponse.BodyHandlers.ofString()).body());
                } catch (final IOException ex) {
                    got.add(ex.toString());
                }
            }
        }

        assertThat(got).containsExactly("marker", "marker");
        answering.join();
        assertThat(bodies).containsExactly("", "01234");
    }

    @Test
    void requestsSentAheadAreLeftOutAndTheAnswerStaysWhole() throws Exception {
        serve(EgressProxy.Speaks.HTTP, 5);
        final String request = "GET /1 HTTP/1.1\r\nHost: a.example.org\r\n\r\n";

        assertThat(passed(request + request.replace("/1", "/2").repeat(500), 0))
                .contains("GET /1 ")
                .doesNotContain("GET /2 ");
    }

    @Test
    void aBodyIsPassedOnByItsLengthOrItsChunksAndNoFurther() throws Exception {
        serve(EgressProxy.Speaks.HTTP, 5);
        final String hidden = "GET /2 HTTP/1.1\r\nHost: b.example.org\r\n\r\n";

        assertThat(
                        passed(
                                "POST / HTTP/1.1\r\nHost: a.example.org\r\nContent-Length: 5\r\n\r\n"
                                        + "01234"
                                        + hidden,
                                5))
                .endsWith("\r\n\r\n01234");
        final String chunks = "5\r\n01234\r\na\r\n0123456789\r\n0\r\n\r\n";
        assertThat(
                        passed(
                                "POST / HTTP/1.1\r\nHost: a.example.org\r\n"
                                        + "Transfer-Encoding: chunked\r\n\r\n"
                                        + "5;x=y\r\n01234\r\n00A\r\n0123456789\r\n0\r\nX: y\r\n\r\n"
                                        + hidden,
                                chunks.length()))
                .endsWith("\r\n\r\n" + chunks);
    }

    @Test
    void anAnswerBeforeTheBodyIsWholeIsCarried() throws Exception {
        serve(EgressProxy.Speaks.HTTP, 5);
        final Socket client = client();
        send(
                client,
                "POST / HTTP/1.1\r\nHost: a.example.org\r\nContent-Length: 5\r\n"
                        + "Expect: 100-continue\r\n\r\n");
        final Socket there = arrived();
        until(there, "\r\n\r\n");
        send(there, "HTTP/1.1 100 Continue\r\n\r\n");
        assertThat(until(client, "\r\n\r\n")).startsWith("HTTP/1.1 100 ");
        send(client, "01234");
        assertThat(there.getInputStream().readNBytes(5)).isEqualTo("01234".getBytes());
        send(there, ANSWER);
        there.close();

        assertThat(rest(client)).isEqualTo(ANSWER);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Host: a.example.org|Host: b.example.org",
                "Host: a.example.org|host: a.example.org",
                "Accept: */*",
                "Host: b.example.org",
                "Host: 127.0.0.1",
                "Host: [::1]",
                "Host: a.example.org, b.example.org",
                "Host: a.example.org@b.example.org",
                "Host: a.example.org|Content-Length: 5|Content-Length: 6",
                "Host: a.example.org|Content-Length: 5|Content-Length: 5",
                "Host: a.example.org|Content-Length: 5, 5",
                "Host: a.example.org|Content-Length: +5",
                "Host: a.example.org|Content-Length: -1",
                "Host: a.example.org|Content-Length: 99999999999999999999",
                "Host: a.example.org|Content-Length: 5|Transfer-Encoding: chunked",
                "Host: a.example.org|Transfer-Encoding: chunked|Transfer-Encoding: chunked",
                "Host: a.example.org|Transfer-Encoding: gzip, chunked",
                "Host: a.example.org|Transfer-Encoding: xchunked",
                "Host: a.example.org|Transfer-Encoding : chunked",
                "Host: a.example.org|X: y| Content-Length: 5",
                "Host: a.example.org|Connection: Host",
                "Host: a.example.org|Connection: close|Connection: x ,\tCONTENT-length ",
                "Host: a.example.org|Content-Length: 5|Connection: content-length",
                "Host: a.example.org|Transfer-Encoding: chunked|Connection: ,transfer-Encoding",
                "Host: a.example.org|X: y\rTransfer-Encoding: chunked",
                "Host: a.example.org|X: y\nTransfer-Encoding: chunked",
                "Host: a.example.org|X: \0"
            })
    void aRequestTwoReadersCouldReadApartNeverReachesTheServer(final String headers)
            throws Exception {
        serve(EgressProxy.Speaks.HTTP, 5);
        final Socket client = client();
        send(client, "POST / HTTP/1.1\r\n" + headers.replace("|", "\r\n") + "\r\n\r\n0\r\n\r\n");

        assertThat(rest(client)).isIn("", "(reset)");
        refused(" refused: ");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "GET http://b.example.org/ HTTP/1.1",
                "CONNECT a.example.org:443 HTTP/1.1",
                "PRI * HTTP/2.0",
                "GET /",
                "GET / x HTTP/1.1",
                "G(T / HTTP/1.1"
            })
    void aRequestLineThatIsNotAPlainPathsIsClosed(final String line) throws Exception {
        serve(EgressProxy.Speaks.HTTP, 5);
        final Socket client = client();
        send(client, line + "\r\nHost: a.example.org\r\n\r\n");

        assertThat(rest(client)).isIn("", "(reset)");
        refused(" refused: ");
    }

    @Test
    void aHeadThatIsCutOffIsNoRequest() throws Exception {
        serve(EgressProxy.Speaks.HTTP, 5);
        final Socket client = client();
        send(client, "GET / HTTP/1.1\r\nHost: a.example.org\r\n");
        client.shutdownOutput();

        assertThat(rest(client)).isIn("", "(reset)");
        refused("refused: its request does not read, or was cut off");
    }

    @ParameterizedTest
    @ValueSource(strings = {"+5\r\n01234\r\n", "5\r\n012345\r\n", "\r\n", "5\n01234\r\n", "x"})
    void aBodyWhoseChunksDoNotReadEndsBrokenOff(final String chunks) throws Exception {
        serve(EgressProxy.Speaks.HTTP, 5);
        final Socket client = client();
        send(
                client,
                "POST / HTTP/1.1\r\nHost: a.example.org\r\nTransfer-Encoding: chunked\r\n\r\n"
                        + chunks);
        client.shutdownOutput();
        final Socket there = arrived();

        assertThat(rest(there)).as("no end of a body").doesNotContain("0\r\n\r\n");
        assertThat(rest(client)).isEqualTo("(reset)");
    }

    @Test
    void aClientThatStaysAfterItsAnswerIsClosedInTime() throws Exception {
        serve(EgressProxy.Speaks.HTTP, 5);
        final Socket client = client();
        send(client, "GET / HTTP/1.1\r\nHost: a.example.org\r\n\r\n");
        final Socket there = arrived();
        until(there, "\r\n\r\n");
        send(there, ANSWER);
        there.shutdownOutput();
        assertThat(rest(client)).isEqualTo(ANSWER);

        final CountDownLatch ended = new CountDownLatch(1);
        Thread.ofVirtual()
                .start(
                        () -> {
                            try {
                                rest(there);
                            } catch (final IOException ex) {
                                // Ended either way.
                            }
                            ended.countDown();
                        });
        assertThat(ended.await(5, TimeUnit.SECONDS)).as("the server's side ended").isTrue();
    }

    private SSLContext certified() throws Exception {
        final Path store = dir.resolve("server.p12");
        final Process process =
                new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "keytool")
                                        .toString(),
                                "-genkeypair",
                                "-alias",
                                "server",
                                "-keyalg",
                                "EC",
                                "-dname",
                                "CN=" + ALLOWED,
                                "-ext",
                                "san=dns:" + ALLOWED,
                                "-storepass",
                                "test-only",
                                "-keystore",
                                store.toString())
                        .redirectErrorStream(true)
                        .start();
        final String said = new String(process.getInputStream().readAllBytes());
        assertThat(process.waitFor()).as(said).isZero();
        final KeyStore keys = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(store)) {
            keys.load(in, "test-only".toCharArray());
        }
        final KeyManagerFactory own =
                KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        own.init(keys, "test-only".toCharArray());
        final TrustManagerFactory trusted =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trusted.init(keys);
        final SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(own.getKeyManagers(), trusted.getTrustManagers(), null);
        return tls;
    }
}
