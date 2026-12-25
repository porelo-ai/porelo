package org.fuin.porelo.supervisor;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Where a broker sends a task's request in a test, over TCP or a socket on this host: it keeps the
 * head of every request and answers as the test says.
 */
final class Destination implements AutoCloseable {

    /** Writes the whole answer, the request's body read by then. */
    @FunctionalInterface
    interface Answer {
        void write(OutputStream out) throws Exception;
    }

    private final ServerSocketChannel server;

    private final String address;

    private final List<HttpHead> heads = new CopyOnWriteArrayList<>();

    private Destination(ServerSocketChannel server, String address, Answer answer) {
        this.server = server;
        this.address = address;
        Thread.ofVirtual().start(() -> accept(answer));
    }

    static Destination tcp(Answer answer) throws IOException {
        final ServerSocketChannel server = ServerSocketChannel.open();
        server.bind(new InetSocketAddress("127.0.0.1", 0));
        final SocketAddress bound = server.getLocalAddress();
        return new Destination(
                server, "http://127.0.0.1:" + ((InetSocketAddress) bound).getPort(), answer);
    }

    static Destination unix(Path dir, Answer answer) throws IOException {
        final Path socket = Files.createDirectories(dir.resolve("porelo/mcp")).resolve("task.sock");
        final ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        server.bind(UnixDomainSocketAddress.of(socket));
        return new Destination(server, "unix:" + socket, answer);
    }

    /** An answer of one JSON body. */
    static Answer json(String body) {
        return out ->
                out.write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                                        + body.length()
                                        + "\r\nConnection: close\r\n\r\n"
                                        + body)
                                .getBytes(StandardCharsets.UTF_8));
    }

    private void accept(Answer answer) {
        while (server.isOpen()) {
            try {
                final SocketChannel channel = server.accept();
                Thread.ofVirtual().start(() -> serve(channel, answer));
            } catch (IOException ex) {
                return;
            }
        }
    }

    private void serve(SocketChannel channel, Answer answer) {
        try (channel) {
            final InputStream in = new BufferedInputStream(Channels.newInputStream(channel));
            final HttpHead head = HttpHead.read(in);
            if (head != null) {
                heads.add(head);
                drain(head, in);
                final OutputStream out = Channels.newOutputStream(channel);
                answer.write(out);
                out.flush();
            }
        } catch (Exception ex) {
            // The test's assertions say what went wrong.
        }
    }

    /** Reads the body: closed with some of it unread, the socket would break the sender's write. */
    private static void drain(HttpHead head, InputStream in) throws IOException {
        final String length = head.value("content-length");
        if (length != null) {
            in.skipNBytes(Long.parseLong(length));
        } else if (head.value("transfer-encoding") != null) {
            final StringBuilder read = new StringBuilder();
            while (read.indexOf("0\r\n\r\n") < 0) {
                final int next = in.read();
                if (next < 0) {
                    return;
                }
                read.append((char) next);
            }
        }
    }

    String address() {
        return address;
    }

    List<HttpHead> heads() {
        return heads;
    }

    @Override
    public void close() throws IOException {
        server.close();
    }

    /** A free port a broker of a test listens on, for the connections of this account. */
    static VaultProxy.Port here() {
        return new VaultProxy.Port(0, SameAccount.ofThisProcess(line -> {}));
    }

    /** Opens one connection to a broker, as a task's program does. */
    static SocketChannel connected(int port) throws IOException {
        return SocketChannel.open(new InetSocketAddress("127.0.0.1", port));
    }

    /** Sends one request to a broker and reads the whole answer. */
    static String send(int port, String request) throws IOException {
        try (SocketChannel channel = connected(port)) {
            Channels.newOutputStream(channel).write(request.getBytes(StandardCharsets.UTF_8));
            return new String(
                    Channels.newInputStream(channel).readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
