package org.fuin.porelo.testing;

import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * One connection to a daemon's socket, kept across what a test does to the socket: unlike {@link
 * DaemonClient}, it never connects anew.
 */
public final class KeptConnection implements Closeable {

    private static final int WITHIN_SECONDS = 10;

    private final SocketChannel channel;

    private final InputStream in;

    /**
     * Connects.
     *
     * @param socket The daemon's socket.
     * @throws IOException If nothing listens there.
     */
    public KeptConnection(final Path socket) throws IOException {
        channel = SocketChannel.open(UnixDomainSocketAddress.of(socket));
        in = Channels.newInputStream(channel);
    }

    /**
     * Reads the socket's description of itself.
     *
     * @return The document, or {@code null} when the connection was ended.
     * @throws IOException If the answer cannot be read, or none came in time.
     */
    public @Nullable Map<String, Object> describe() throws IOException {
        return exchange("GET /openapi HTTP/1.1\r\nHost: localhost\r\n\r\n");
    }

    /**
     * Sends one call.
     *
     * @param call The call's name.
     * @param members The request's members.
     * @param accept The media type asked for.
     * @return The answer's members, or the error as {@code error} with its {@code parameters};
     *     {@code null} when the connection was ended, before the call could be written or after.
     * @throws IOException If the answer cannot be read, or none came in time.
     */
    public @Nullable Map<String, Object> ask(
            final String call, final Map<String, ?> members, final String accept)
            throws IOException {
        final String body = Json.write(members);
        return exchange(
                "POST /"
                        + DaemonClient.path(call)
                        + " HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\nAccept: "
                        + accept
                        + "\r\nContent-Length: "
                        + body.getBytes(StandardCharsets.UTF_8).length
                        + "\r\n\r\n"
                        + body);
    }

    /**
     * Says whether the daemon sends anything more within a second.
     *
     * @return {@code true} if a byte came; {@code false} if none did or the connection ended.
     * @throws IOException If the connection cannot be read.
     */
    public boolean saysMore() throws IOException {
        try {
            return !Integer.valueOf(-1).equals(within(in::read, 1));
        } catch (SocketTimeoutException quiet) {
            return false;
        }
    }

    @Override
    public void close() throws IOException {
        channel.close();
    }

    @SuppressWarnings("unchecked") // what answer() gives
    private @Nullable Map<String, Object> exchange(final String request) throws IOException {
        try {
            final ByteBuffer bytes = ByteBuffer.wrap(request.getBytes(StandardCharsets.UTF_8));
            while (bytes.hasRemaining()) {
                channel.write(bytes);
            }
        } catch (IOException ended) {
            // The daemon ended it first: answered nothing, as when it ends it after the call.
            return null;
        }
        return (Map<String, Object>) within(this::answer, WITHIN_SECONDS);
    }

    @SuppressWarnings("unchecked") // a JSON object's names are texts
    private @Nullable Map<String, Object> answer() throws IOException {
        final StringBuilder head = new StringBuilder();
        while (head.indexOf("\r\n\r\n") < 0) {
            final int next;
            try {
                next = in.read();
            } catch (IOException ended) {
                return null;
            }
            if (next < 0) {
                if (head.isEmpty()) {
                    return null;
                }
                throw new EOFException("Ended within the head: " + head);
            }
            head.append((char) next);
        }
        int length = -1;
        for (final String line : head.toString().split("\r\n")) {
            if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                length = Integer.parseInt(line.substring(line.indexOf(':') + 1).strip());
            }
        }
        if (length < 0) {
            throw new IOException("No length in the head: " + head);
        }
        final byte[] body = in.readNBytes(length);
        if (body.length < length) {
            throw new EOFException("Ended within the body");
        }
        return new LinkedHashMap<>(
                (Map<String, Object>) Json.parseExact(new String(body, StandardCharsets.UTF_8)));
    }

    @FunctionalInterface
    private interface Reading {
        @Nullable Object read() throws IOException;
    }

    private static @Nullable Object within(final Reading reading, final int seconds)
            throws IOException {
        final CompletableFuture<@Nullable Object> read = new CompletableFuture<>();
        Thread.ofVirtual()
                .start(
                        () -> {
                            try {
                                read.complete(reading.read());
                            } catch (IOException | RuntimeException ex) {
                                read.completeExceptionally(ex);
                            }
                        });
        try {
            return read.get(seconds, TimeUnit.SECONDS);
        } catch (TimeoutException ex) {
            throw new SocketTimeoutException("No whole answer within " + seconds + " s");
        } catch (ExecutionException ex) {
            throw new IOException(ex.getCause());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException(ex);
        }
    }
}
