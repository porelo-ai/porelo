package org.fuin.porelo.containers;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/** The one answer of a connection, after which it ends. */
final class Reply {

    /** The number Docker gives standard output in a stream. */
    static final int OUTPUT = 1;

    /** The number Docker gives standard error in a stream. */
    static final int ERRORS = 2;

    private static final Map<Integer, String> REASONS =
            Map.ofEntries(
                    Map.entry(101, "UPGRADED"),
                    Map.entry(200, "OK"),
                    Map.entry(201, "Created"),
                    Map.entry(204, "No Content"),
                    Map.entry(304, "Not Modified"),
                    Map.entry(400, "Bad Request"),
                    Map.entry(403, "Forbidden"),
                    Map.entry(404, "Not Found"),
                    Map.entry(409, "Conflict"),
                    Map.entry(413, "Content Too Large"),
                    Map.entry(500, "Internal Server Error"),
                    Map.entry(501, "Not Implemented"),
                    Map.entry(503, "Service Unavailable"));

    private final OutputStream out;

    private final boolean headOnly;

    private boolean begun;

    /**
     * Constructor.
     *
     * @param out The connection.
     * @param headOnly Whether the request wants no body, as a HEAD does.
     */
    Reply(final OutputStream out, final boolean headOnly) {
        this.out = out;
        this.headOnly = headOnly;
    }

    boolean begun() {
        return begun;
    }

    void json(final int status, final Object value) throws IOException {
        whole(status, "application/json", Json.write(value) + "\n");
    }

    void text(final String text) throws IOException {
        whole(200, "text/plain; charset=utf-8", text);
    }

    /** An answer without a body, as Docker gives for a start or a removal. */
    void empty(final int status) throws IOException {
        write(head(status, null, "").getBytes(StandardCharsets.UTF_8));
    }

    /** A refusal in Docker's own form, whose message a build prints. */
    void refused(final int status, final String message) throws IOException {
        json(status, Map.of("message", "Porelo: " + message));
    }

    private void whole(final int status, final String type, final String body) throws IOException {
        final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        final byte[] head =
                head(status, type, "Content-Length: " + bytes.length + "\r\n")
                        .getBytes(StandardCharsets.UTF_8);
        final ByteBuffer all = ByteBuffer.allocate(head.length + (headOnly ? 0 : bytes.length));
        all.put(head);
        if (!headOnly) {
            all.put(bytes);
        }
        write(all.array());
    }

    private void write(final byte[] bytes) throws IOException {
        begun = true;
        out.write(bytes);
        out.flush();
    }

    private static String head(
            final int status, final @Nullable String type, final String further) {
        return "HTTP/1.1 "
                + status
                + " "
                + REASONS.getOrDefault(status, "Unknown")
                + "\r\n"
                + "Api-Version: "
                + Call.VERSION
                + "\r\n"
                + "OSType: linux\r\n"
                + "Docker-Experimental: false\r\n"
                + (type == null ? "" : "Content-Type: " + type + "\r\n")
                + further
                + (status == 101
                        ? "Connection: Upgrade\r\nUpgrade: tcp\r\n\r\n"
                        : "Connection: close\r\n\r\n");
    }

    /**
     * Begins a stream that lasts until the connection ends.
     *
     * @param upgraded Whether the client asked to leave HTTP for it.
     * @param framed Whether output and errors are told apart by Docker's frames.
     * @return Where it goes.
     * @throws IOException When the client is gone.
     */
    Stream stream(final boolean upgraded, final boolean framed) throws IOException {
        write(
                head(
                                upgraded ? 101 : 200,
                                framed
                                        ? "application/vnd.docker.multiplexed-stream"
                                        : "application/vnd.docker.raw-stream",
                                "")
                        .getBytes(StandardCharsets.UTF_8));
        return new Stream(out, framed);
    }

    /**
     * Begins an archive, which goes in chunks, so that a client can tell one that broke off.
     *
     * @param stat What Docker says of what is in it.
     * @return Where it goes, to be closed only once it is whole, which leaves the connection open;
     *     {@code null} when only the head was asked for.
     * @throws IOException When the client is gone.
     */
    @Nullable OutputStream archive(final String stat) throws IOException {
        write(
                head(
                                200,
                                "application/x-tar",
                                "X-Docker-Container-Path-Stat: "
                                        + stat
                                        + "\r\nTransfer-Encoding: chunked\r\n")
                        .getBytes(StandardCharsets.UTF_8));
        return headOnly ? null : new Chunks(out);
    }

    /** Writes a body in chunks; its close writes the last one. */
    private static final class Chunks extends OutputStream {

        private static final byte[] END = {'\r', '\n'};

        private final OutputStream out;

        private Chunks(final OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(final int one) throws IOException {
            write(new byte[] {(byte) one}, 0, 1);
        }

        @Override
        public void write(final byte[] bytes, final int at, final int length) throws IOException {
            // An empty chunk would be the last one.
            if (length > 0) {
                chunk(bytes, at, length);
            }
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        @Override
        public void close() throws IOException {
            chunk(END, 0, 0);
            out.flush();
        }

        private void chunk(final byte[] bytes, final int at, final int length) throws IOException {
            final byte[] size =
                    (Integer.toHexString(length) + "\r\n").getBytes(StandardCharsets.US_ASCII);
            out.write(
                    ByteBuffer.allocate(size.length + length + END.length)
                            .put(size)
                            .put(bytes, at, length)
                            .put(END)
                            .array());
        }
    }

    /** A program's output on its way to the client, written by two threads in turn. */
    static final class Stream {

        private final OutputStream out;

        private final boolean framed;

        private Stream(final OutputStream out, final boolean framed) {
            this.out = out;
            this.framed = framed;
        }

        synchronized void write(final int kind, final byte[] bytes, final int length)
                throws IOException {
            final ByteBuffer frame = ByteBuffer.allocate((framed ? 8 : 0) + length);
            if (framed) {
                frame.put((byte) kind).put(new byte[3]).putInt(length);
            }
            out.write(frame.put(bytes, 0, length).array());
            out.flush();
        }
    }
}
