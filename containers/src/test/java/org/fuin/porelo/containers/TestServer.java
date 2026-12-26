package org.fuin.porelo.containers;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.contracts.base.StrictJson;
import org.fuin.porelo.supervisor.Acceptor;

/** A server on a real port over a podman in memory, and a client that writes its own bytes. */
final class TestServer implements AutoCloseable {

    static final String TASK = "a".repeat(64);

    static final String OTHER_TASK = "b".repeat(64);

    static final String POSTGRES = "c".repeat(64);

    static final String DIGEST = "sha256:" + "d".repeat(64);

    static final String TASK_IMAGE = "7".repeat(64);

    /** Names a folder that is not there. */
    static final ContainerPolicy.Carrier NO_CARRIER =
            new ContainerPolicy.Carrier(Path.of("/nowhere/carrier"), "ld-linux.so.2");

    static final ContainerPolicy POLICY = policy(false, NO_CARRIER);

    static ContainerPolicy policy(final boolean gvisor, final ContainerPolicy.Carrier carrier) {
        return new ContainerPolicy(
                List.of(
                        ContainerPolicy.Image.of("postgres:16", POSTGRES, DIGEST),
                        ContainerPolicy.Image.of(
                                "quay.io/corp/redis:7",
                                "e".repeat(64),
                                "sha256:" + "1".repeat(64))),
                3,
                "porelo-task.slice",
                gvisor,
                TASK_IMAGE,
                carrier);
    }

    static final String CREATE = "{\"Image\":\"postgres:16\"}";

    final FakeEngine engine = new FakeEngine();

    final FakeForwards forwards = new FakeForwards();

    final List<String> log = new CopyOnWriteArrayList<>();

    final ContainerRecords records;

    private final AtomicInteger keys = new AtomicInteger();

    final Path folder;

    final Path carrier;

    private final ContainerServer server;

    private final int port;

    TestServer(final Path directory) throws IOException {
        this(directory, (peers, here) -> peers, Duration.ofSeconds(20), false);
    }

    /** A server of a task under gVisor. */
    static TestServer underGvisor(final Path directory) throws IOException {
        return new TestServer(directory, (peers, here) -> peers, Duration.ofSeconds(20), true);
    }

    TestServer(final Path directory, final Acceptor.Accounts accounts, final Duration arrival)
            throws IOException {
        this(directory, accounts, arrival, false);
    }

    private TestServer(
            final Path directory,
            final Acceptor.Accounts accounts,
            final Duration arrival,
            final boolean gvisor)
            throws IOException {
        carrier = Files.createDirectories(directory.resolve("carrier"));
        for (final String each :
                List.of(ContainerPolicy.Carrier.PROGRAM, "ld-linux.so.2", "bash", "sleep", "tar")) {
            Files.writeString(carrier.resolve(each), "");
        }
        folder = directory.resolve("records");
        records = ContainerRecords.create(folder);
        final ServerSocketChannel listener =
                ServerSocketChannel.open()
                        .bind(new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 0), 512);
        port = ((InetSocketAddress) listener.getLocalAddress()).getPort();
        server =
                new ContainerServer(
                        listener,
                        accounts,
                        new ContainerServer.Parts(
                                TASK,
                                policy(
                                        gvisor,
                                        new ContainerPolicy.Carrier(carrier, "ld-linux.so.2")),
                                records,
                                engine,
                                forwards,
                                log::add),
                        arrival);
        Thread.ofPlatform().daemon(true).start(server::serve);
    }

    /** What came back: the status, the head and the bytes after it. */
    record Answer(int status, String head, byte[] body) {

        String text() {
            return new String(body, StandardCharsets.UTF_8);
        }

        Object json() {
            return StrictJson.parse(body);
        }

        Object at(final Object... way) {
            Object at = json();
            for (final Object each : way) {
                at =
                        at instanceof List<?> list
                                ? list.get((Integer) each)
                                : ((Map<?, ?>) at).get(each);
            }
            return at;
        }
    }

    Socket connect() throws IOException {
        final Socket socket = new Socket(InetAddress.ofLiteral("127.0.0.1"), port);
        socket.setSoTimeout(20_000);
        return socket;
    }

    /** A connection of the task: a socket for the answer and one for the client's bytes. */
    static final class Pair implements AutoCloseable {

        final Socket down;

        final Socket up;

        private Pair(final Socket down, final Socket up) {
            this.down = down;
            this.up = up;
        }

        /** Ends the client's side alone. */
        void end() throws IOException {
            up.shutdownOutput();
        }

        @Override
        public void close() throws IOException {
            down.close();
            up.close();
        }
    }

    /** A key no other pair has. */
    String key() {
        return "4711." + keys.incrementAndGet();
    }

    /** Opens one direction and reads the answer to its head. */
    Socket half(final String direction, final String key, final String target) throws IOException {
        final Socket socket = connect();
        send(
                socket,
                "CONNECT " + direction + "." + key + "." + target + " HTTP/1.0\r\nA: b\r\n\r\n");
        final String head = head(socket.getInputStream());
        if (!head.equals("HTTP/1.0 200 OK\r\n\r\n")) {
            throw new AssertionError("no half: " + head);
        }
        return socket;
    }

    Pair pair(final String target) throws IOException {
        final String key = key();
        final Socket down = half("down", key, target);
        return new Pair(down, half("up", key, target));
    }

    static void send(final Socket socket, final String text) throws IOException {
        socket.getOutputStream().write(text.getBytes(StandardCharsets.ISO_8859_1));
        socket.getOutputStream().flush();
    }

    /** Sends bytes as they are and reads until the server ends the connection. */
    Answer raw(final String request) throws IOException {
        try (Socket socket = connect()) {
            send(socket, request);
            return read(socket);
        }
    }

    static Answer read(final Socket socket) throws IOException {
        final String head = head(socket.getInputStream());
        return new Answer(
                head.isEmpty() ? 0 : Integer.parseInt(head.split(" ")[1]),
                head,
                socket.getInputStream().readAllBytes());
    }

    static String head(final InputStream in) throws IOException {
        final StringBuilder head = new StringBuilder();
        int read;
        while (head.indexOf("\r\n\r\n") < 0 && (read = in.read()) >= 0) {
            head.append((char) read);
        }
        return head.toString();
    }

    Answer call(final String method, final String target, final String body) throws IOException {
        return raw(request(method, target, body));
    }

    static String request(final String method, final String target, final String body) {
        final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return method
                + " "
                + target
                + " HTTP/1.1\r\nHost: localhost\r\n"
                + (bytes.length == 0
                        ? ""
                        : "Content-Type: application/json\r\nContent-Length: "
                                + bytes.length
                                + "\r\n")
                + "\r\n"
                + new String(bytes, StandardCharsets.ISO_8859_1);
    }

    Answer get(final String target) throws IOException {
        return call("GET", target, "");
    }

    Answer post(final String target) throws IOException {
        return call("POST", target, "");
    }

    /** Makes a container and returns its id. */
    String created(final String body) throws IOException {
        final Answer answer = call("POST", "/v1.44/containers/create", body);
        if (answer.status() != 201) {
            throw new AssertionError("not created: " + answer.head() + answer.text());
        }
        return (String) answer.at("Id");
    }

    String started(final String body) throws IOException {
        final String id = created(body);
        final Answer answer = post("/v1.44/containers/" + id + "/start");
        if (answer.status() != 204) {
            throw new AssertionError("not started: " + answer.head() + answer.text());
        }
        return id;
    }

    /** All that lies in the records' folder. */
    String written() throws IOException {
        final StringBuilder all = new StringBuilder();
        try (var files = Files.list(folder)) {
            for (final Path each : files.filter(Files::isRegularFile).toList()) {
                all.append(each.getFileName()).append(Files.readString(each));
            }
        }
        return all.toString();
    }

    @Override
    public void close() {
        server.close();
    }
}
