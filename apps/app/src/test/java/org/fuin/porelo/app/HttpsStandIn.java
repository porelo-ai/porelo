package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.jspecify.annotations.Nullable;

/**
 * A service at an https host of another name than this machine's, on https's own port: every client
 * this process builds while it stands reaches it under that name, through a tunnel, and an account
 * trusts it by its authority file. It records what arrived.
 */
public final class HttpsStandIn implements AutoCloseable {

    private static final String PASSWORD = "test-password";

    private final String host;

    private final List<String> arrived = new CopyOnWriteArrayList<>();

    private final HttpsServer server;

    private final ServerSocket tunnel;

    private final @Nullable ProxySelector before = ProxySelector.getDefault();

    /**
     * Starts it.
     *
     * @param dir Where its key is kept.
     * @param host The host it answers for.
     * @param authority The account's file of further authorities, which gets its certificate.
     */
    public HttpsStandIn(final Path dir, final String host, final Path authority) throws Exception {
        this.host = host;
        final Path keystore = dir.resolve("stand-in.p12");
        keytool(
                keystore,
                "-genkeypair",
                "-alias",
                "service",
                "-keyalg",
                "EC",
                "-dname",
                "CN=" + host,
                "-ext",
                "san=dns:" + host);
        Files.createDirectories(authority.getParent());
        keytool(
                keystore,
                "-exportcert",
                "-rfc",
                "-alias",
                "service",
                "-file",
                authority.toString());
        final KeyStore keys = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keystore)) {
            keys.load(in, PASSWORD.toCharArray());
        }
        final KeyManagerFactory managers =
                KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, PASSWORD.toCharArray());
        final SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(managers.getKeyManagers(), null, null);
        final InetAddress loopback = InetAddress.ofLiteral("127.0.0.1");
        server = HttpsServer.create(new InetSocketAddress(loopback, 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.createContext(
                "/",
                exchange -> {
                    try (exchange) {
                        arrived.add(
                                exchange.getRequestMethod()
                                        + " "
                                        + exchange.getRequestURI()
                                        + " "
                                        + exchange.getRequestHeaders().getFirst("Authorization"));
                        final byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        exchange.sendResponseHeaders(200, body.length);
                        exchange.getResponseBody().write(body);
                    }
                });
        server.start();
        tunnel = new ServerSocket(0, 50, loopback);
        Thread.ofVirtual().start(this::tunnels);
        ProxySelector.setDefault(new ToTheTunnel());
    }

    /**
     * Returns what arrived since it was last asked.
     *
     * @return Each request's method, path and Authorization header.
     */
    public List<String> arrived() {
        final List<String> all = List.copyOf(arrived);
        arrived.clear();
        return all;
    }

    @Override
    public void close() throws IOException {
        ProxySelector.setDefault(before);
        tunnel.close();
        server.stop(0);
    }

    /** Sends the one host through the tunnel and leaves every other as it was. */
    private final class ToTheTunnel extends ProxySelector {

        @Override
        public List<Proxy> select(final URI uri) {
            if (host.equals(uri.getHost())) {
                return List.of(new Proxy(Proxy.Type.HTTP, tunnel.getLocalSocketAddress()));
            }
            return before == null ? List.of(Proxy.NO_PROXY) : before.select(uri);
        }

        @Override
        public void connectFailed(
                final URI uri, final SocketAddress address, final IOException failure) {
            if (before != null && !host.equals(uri.getHost())) {
                before.connectFailed(uri, address, failure);
            }
        }
    }

    private void tunnels() {
        while (!tunnel.isClosed()) {
            try {
                final Socket client = tunnel.accept();
                Thread.ofVirtual().start(() -> tunnel(client));
            } catch (final IOException ex) {
                // Closed: the loop ends.
            }
        }
    }

    private void tunnel(final Socket client) {
        try (client;
                Socket service = new Socket()) {
            final String asked = head(client.getInputStream());
            if (!asked.startsWith("CONNECT " + host + ":443 ")) {
                client.getOutputStream()
                        .write("HTTP/1.1 403 Refused\r\n\r\n".getBytes(StandardCharsets.UTF_8));
                return;
            }
            service.connect(server.getAddress());
            client.getOutputStream()
                    .write("HTTP/1.1 200 OK\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            final Thread up =
                    Thread.ofVirtual()
                            .start(
                                    () -> {
                                        carry(client, service);
                                    });
            carry(service, client);
            up.interrupt();
        } catch (final IOException ex) {
            // One side ended; the client sees its connection end.
        }
    }

    private static void carry(final Socket from, final Socket to) {
        try {
            from.getInputStream().transferTo(to.getOutputStream());
            to.shutdownOutput();
        } catch (final IOException ex) {
            // One side ended.
        }
    }

    private static String head(final InputStream in) throws IOException {
        final StringBuilder head = new StringBuilder();
        while (head.indexOf("\r\n\r\n") < 0) {
            final int next = in.read();
            if (next < 0) {
                break;
            }
            head.append((char) next);
        }
        return head.toString();
    }

    private static void keytool(final Path keystore, final String... arguments) throws Exception {
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                Path.of(System.getProperty("java.home"), "bin", "keytool")
                                        .toString()));
        command.addAll(List.of(arguments));
        command.addAll(List.of("-keystore", keystore.toString(), "-storepass", PASSWORD));
        final Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        final String said =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor()).as(said).isZero();
    }
}
