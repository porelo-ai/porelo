package org.fuin.porelo.supervisor;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * One plain HTTP request as {@link EgressProxy} passes it on: written anew from what was read, so
 * the server reads the same one request the proxy decided on.
 *
 * <p>One that asks for another protocol is passed on without asking: a server may answer it as any
 * other, and {@link PlainAnswer} lets no change through.
 *
 * <p>Whatever two readers could take for two requests, or for one to another host, is refused.
 */
final class PlainRequest {

    private static final Pattern TOKEN = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");

    /** A length without a sign, short enough to be a number. */
    private static final Pattern LENGTH = Pattern.compile("[0-9]{1,18}");

    private static final Pattern CHUNK_SIZE = Pattern.compile("[0-9A-Fa-f]{1,15}");

    private static final Pattern PORT = Pattern.compile(":[0-9]{1,5}");

    /** A chunk's size, what may stand behind it, or one trailer. */
    private static final int LONGEST_LINE = 8 * 1024;

    private static final int CHUNKED = -1;

    /** What is said of the connection the proxy makes itself. */
    private static final List<String> OF_THE_CONNECTION =
            List.of("connection", "keep-alive", "proxy-connection", "upgrade", "http2-settings");

    /** What the request is read by, so it is never left out of it. */
    private static final List<String> OF_THE_REQUEST =
            List.of("host", "content-length", "transfer-encoding");

    private final String host;

    private final String head;

    /** The body's bytes, {@link #CHUNKED}, or none. */
    private final long length;

    private PlainRequest(String host, String head, long length) {
        this.host = host;
        this.head = head;
        this.length = length;
    }

    /**
     * Reads the head of a request, and nothing of its body.
     *
     * @param in Where the client's bytes come from.
     * @return The request.
     * @throws Refusal If it is none, or one that is not passed on.
     * @throws IOException If reading failed.
     */
    static PlainRequest read(InputStream in) throws IOException {
        final FirstBytes first = new FirstBytes(in);
        final @Nullable HttpHead head;
        try {
            head = HttpHead.read(first);
        } catch (Refusal ex) {
            throw ex;
        } catch (IOException ex) {
            // Never its words: they repeat the request.
            throw new Refusal("its request does not read, or was cut off");
        }
        final String raw = new String(first.taken(), StandardCharsets.ISO_8859_1);
        if (head == null) {
            throw new Refusal(raw.isEmpty() ? "it sent nothing" : "it is no HTTP request");
        }
        return of(head, raw);
    }

    private static PlainRequest of(HttpHead head, String raw) throws Refusal {
        final String version = checked(raw);
        if (!TOKEN.matcher(head.method()).matches()) {
            throw new Refusal("it is no HTTP request");
        }
        if (!head.target().startsWith("/")
                && !("OPTIONS".equals(head.method()) && "*".equals(head.target()))) {
            throw new Refusal("its request names more than a path");
        }
        final List<String> hosts = all(head, "Host");
        if (hosts.size() != 1) {
            throw new Refusal(
                    hosts.isEmpty() ? "it has no Host header" : "it has more than one Host header");
        }
        final String host = host(hosts.getFirst());
        if (host == null) {
            throw new Refusal("its Host header is no host name");
        }
        final Set<String> left = new HashSet<>(OF_THE_CONNECTION);
        for (final String value : all(head, "Connection")) {
            for (final String named : value.split(",")) {
                left.add(named.strip().toLowerCase(Locale.ROOT));
            }
        }
        if (OF_THE_REQUEST.stream().anyMatch(left::contains)) {
            throw new Refusal("its Connection header names a header the request is read by");
        }
        final long length = length(head, version);
        final StringBuilder anew = new StringBuilder();
        anew.append(head.method()).append(' ').append(head.target()).append(' ').append(version);
        anew.append("\r\n");
        for (int i = 0; i < head.names().size(); i++) {
            if (!left.contains(head.names().get(i).toLowerCase(Locale.ROOT))) {
                anew.append(head.names().get(i)).append(": ").append(head.values().get(i));
                anew.append("\r\n");
            }
        }
        anew.append("Connection: close\r\n\r\n");
        return new PlainRequest(host, anew.toString(), length);
    }

    /** Holds the head as it came to the one form every reader takes alike; returns its version. */
    private static String checked(String raw) throws Refusal {
        if (!raw.endsWith("\r\n\r\n")) {
            throw new Refusal("its request does not read, or was cut off");
        }
        final String[] lines = raw.substring(0, raw.length() - 4).split("\r\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].chars().anyMatch(each -> each < ' ' && each != '\t' || each == 0x7f)) {
                throw new Refusal("its request holds a control character");
            }
            if (i > 0
                    && !TOKEN.matcher(lines[i].substring(0, Math.max(0, lines[i].indexOf(':'))))
                            .matches()) {
                throw new Refusal("a header of its request does not read");
            }
        }
        final String[] parts = lines[0].split(" ", -1);
        if (parts.length != 3 || !(parts[2].equals("HTTP/1.1") || parts[2].equals("HTTP/1.0"))) {
            throw new Refusal("it is no HTTP/1 request");
        }
        return parts[2];
    }

    private static @Nullable String host(String value) {
        final int colon = value.indexOf(':');
        if (colon >= 0 && !PORT.matcher(value.substring(colon)).matches()) {
            return null;
        }
        return HostName.plain(colon < 0 ? value : value.substring(0, colon));
    }

    private static long length(HttpHead head, String version) throws Refusal {
        final List<String> lengths = all(head, "Content-Length");
        final List<String> encodings = all(head, "Transfer-Encoding");
        if (!encodings.isEmpty()) {
            if (!lengths.isEmpty()) {
                throw new Refusal("it gives a length and an encoding of its body");
            }
            if (encodings.size() != 1
                    || !"chunked".equalsIgnoreCase(encodings.getFirst())
                    || "HTTP/1.0".equals(version)) {
                throw new Refusal("its body's encoding is not chunked alone");
            }
            return CHUNKED;
        }
        if (lengths.isEmpty()) {
            return 0;
        }
        if (lengths.size() != 1 || !LENGTH.matcher(lengths.getFirst()).matches()) {
            throw new Refusal("its body's length is repeated or no length");
        }
        return Long.parseLong(lengths.getFirst());
    }

    private static List<String> all(HttpHead head, String name) {
        final List<String> found = new ArrayList<>();
        for (int i = 0; i < head.names().size(); i++) {
            if (head.names().get(i).equalsIgnoreCase(name)) {
                found.add(head.values().get(i));
            }
        }
        return found;
    }

    /**
     * Returns the host it is for.
     *
     * @return The name, in lower case and without a last dot.
     */
    String host() {
        return host;
    }

    /**
     * Passes it on, its body as it arrives, and not one byte past it.
     *
     * @param in The client's bytes behind the head.
     * @param out The server.
     * @throws Refusal If its body is not framed as it says.
     * @throws IOException If reading or writing failed.
     */
    void pass(InputStream in, OutputStream out) throws IOException {
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        if (length != CHUNKED) {
            copy(in, out, length);
            return;
        }
        while (true) {
            final String line = line(in);
            final int semicolon = line.indexOf(';');
            final String size = (semicolon < 0 ? line : line.substring(0, semicolon)).strip();
            if (!CHUNK_SIZE.matcher(size).matches()) {
                throw new Refusal("a chunk of its body has no size");
            }
            final long chunk = Long.parseLong(size, 16);
            if (chunk == 0) {
                break;
            }
            out.write((Long.toHexString(chunk) + "\r\n").getBytes(StandardCharsets.US_ASCII));
            copy(in, out, chunk);
            if (!line(in).isEmpty()) {
                throw new Refusal("a chunk of its body is longer than its size");
            }
            out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
        }
        // Its trailers are read and left out.
        int trailers = 0;
        for (String line = line(in); !line.isEmpty(); line = line(in)) {
            trailers += line.length();
            if (trailers > FirstBytes.LIMIT) {
                throw new Refusal("its body's trailers are too long");
            }
        }
        out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
    }

    private static void copy(InputStream in, OutputStream out, long length) throws IOException {
        final byte[] buffer = new byte[16 * 1024];
        long left = length;
        while (left > 0) {
            final int read = in.read(buffer, 0, (int) Math.min(buffer.length, left));
            if (read < 0) {
                throw new Refusal("its body was cut off");
            }
            out.write(buffer, 0, read);
            left -= read;
        }
    }

    private static String line(InputStream in) throws IOException {
        final StringBuilder line = new StringBuilder();
        for (int read = in.read(); read != '\r'; read = in.read()) {
            if (read < ' ' && read != '\t' || line.length() >= LONGEST_LINE) {
                throw new Refusal("its body is not framed as chunks are");
            }
            line.append((char) read);
        }
        if (in.read() != '\n') {
            throw new Refusal("its body is not framed as chunks are");
        }
        return line.toString();
    }
}
