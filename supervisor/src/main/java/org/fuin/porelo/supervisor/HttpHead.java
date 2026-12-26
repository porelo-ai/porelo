package org.fuin.porelo.supervisor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The request line and headers of one HTTP/1.1 request.
 *
 * <p>Hand-parsed because {@code com.sun.net.httpserver.HttpServer} binds its port itself, and a
 * broker listens on one that is held for it and asks whose a connection is before it reads a byte.
 * Only what a proxy needs is implemented: enough to read a request, decide on it, and reissue it.
 *
 * @param method Request method.
 * @param target Request target, the path and query as sent.
 * @param names Header names in the order received.
 * @param values Header values, positionally matching {@link #names()}.
 */
public record HttpHead(String method, String target, List<String> names, List<String> values) {

    /** Largest head accepted, in bytes. Beyond this a client is confused or hostile. */
    private static final int LIMIT = 64 * 1024;

    private static final Pattern STRICT_LINE = Pattern.compile("[A-Z]+ [!-~]+ HTTP/1\\.[01]");

    /**
     * A field name directly before its colon, and a value without a control character but a tab.
     */
    private static final Pattern STRICT_FIELD =
            Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+:[\\t -~\\x80-\\xff]*");

    private static final Pattern STRICT_LENGTH = Pattern.compile("[0-9]{1,18}");

    /**
     * Constructor with all data.
     *
     * @param method Request method.
     * @param target Request target.
     * @param names Header names.
     * @param values Header values.
     */
    public HttpHead {
        names = List.copyOf(names);
        values = List.copyOf(values);
        if (names.size() != values.size()) {
            throw new IllegalArgumentException("Header names and values must pair up");
        }
    }

    /**
     * Reads a request head from a stream, stopping after the blank line that ends it.
     *
     * @param in Stream positioned at the start of a request.
     * @return The head, or {@code null} when the peer closed without sending one.
     * @throws IOException On a read failure or a malformed head.
     */
    public static @Nullable HttpHead read(InputStream in) throws IOException {
        return read(in, false);
    }

    /**
     * Reads a request head that has one reading alone, for a server that answers it itself: the
     * request line has its three parts, each field name stands directly before its colon, and the
     * head ends with its blank line.
     *
     * @param in Stream positioned at the start of a request.
     * @return The head, or {@code null} when the peer closed without sending one.
     * @throws IOException On a read failure or a head that could be read in two ways.
     */
    public static @Nullable HttpHead readStrict(InputStream in) throws IOException {
        return read(in, true);
    }

    private static @Nullable HttpHead read(InputStream in, boolean strict) throws IOException {

        final String requestLine = line(in);
        if (requestLine == null || requestLine.isEmpty() && !strict) {
            return null;
        }
        if (strict && !STRICT_LINE.matcher(requestLine).matches()) {
            throw new IOException("Malformed request line");
        }
        final String[] parts = requestLine.split(" ");
        if (parts.length < 2) {
            throw new IOException("Malformed request line '" + requestLine + "'");
        }

        final List<String> names = new ArrayList<>();
        final List<String> values = new ArrayList<>();
        String header;
        // Each line is bounded by itself; the head as a whole is bounded here, or a peer that
        // sends short lines and never the blank one grows this list without end.
        int read = requestLine.length() + 2;
        while ((header = line(in)) != null && !header.isEmpty()) {
            read += header.length() + 2;
            if (read > LIMIT) {
                throw new IOException("Request head exceeds " + LIMIT + " bytes");
            }
            if (strict && !STRICT_FIELD.matcher(header).matches()) {
                throw new IOException("Malformed header");
            }
            final int colon = header.indexOf(':');
            if (colon < 1) {
                throw new IOException("Malformed header '" + header + "'");
            }
            names.add(header.substring(0, colon).strip());
            values.add(header.substring(colon + 1).strip());
        }
        if (strict && header == null) {
            throw new IOException("The request head ended without its blank line");
        }
        return new HttpHead(parts[0], parts[1], names, values);
    }

    /**
     * Returns the first value of a header, matched without regard to case.
     *
     * @param name Header name.
     * @return Value, or {@code null} when the header is absent.
     */
    public @Nullable String value(String name) {
        for (int i = 0; i < names.size(); i++) {
            if (names.get(i).equalsIgnoreCase(name)) {
                return values.get(i);
            }
        }
        return null;
    }

    /**
     * Returns the declared body length.
     *
     * @return Length, or {@code -1} when no usable {@code Content-Length} is present.
     */
    public long contentLength() {
        final String value = value("Content-Length");
        if (value == null) {
            return -1;
        }
        try {
            final long length = Long.parseLong(value.strip());
            if (length < 0) {
                // A negative length is not "no body": it is a header that says something
                // impossible, and answering it with an empty body forwards a request the caller did
                // not make. Refused below, where -2 is told apart from absent.
                return MALFORMED;
            }
            return length;
        } catch (NumberFormatException ex) {
            return MALFORMED;
        }
    }

    /**
     * Returns whether the body arrives in chunks rather than with a declared length.
     *
     * @return {@code true} when {@code Transfer-Encoding} names chunked.
     */
    public boolean chunked() {
        final String value = value("Transfer-Encoding");
        return value != null && value.toLowerCase(Locale.ROOT).contains("chunked");
    }

    /**
     * Refuses a head that says in two ways, or in none that can be read, where its body ends: more
     * than one {@code Content-Length} or {@code Transfer-Encoding}, both of them, a length that is
     * no plain number, or an encoding other than {@code chunked}.
     *
     * @throws IOException When it does.
     */
    public void requireOneFraming() throws IOException {
        final List<String> lengths = all("Content-Length");
        final List<String> encodings = all("Transfer-Encoding");
        if (lengths.size() + encodings.size() > 1) {
            throw new IOException("The request says more than once where its body ends");
        }
        if (!lengths.isEmpty() && !STRICT_LENGTH.matcher(lengths.getFirst()).matches()) {
            throw new IOException("Content-Length is no plain number");
        }
        if (!encodings.isEmpty() && !"chunked".equalsIgnoreCase(encodings.getFirst())) {
            throw new IOException("Transfer-Encoding is not chunked");
        }
    }

    /**
     * Reads the whole body of a head with one framing, and nothing after it.
     *
     * @param in Stream positioned after the head.
     * @param limit Largest body accepted, in bytes.
     * @return The body, empty when the head names none.
     * @throws TooLarge When it is larger.
     * @throws IOException On a read failure, two framings, or a body that ends early.
     */
    public byte[] strictBody(InputStream in, int limit) throws IOException {
        requireOneFraming();
        if (chunked()) {
            return readChunked(in, limit);
        }
        final long length = Math.max(0, contentLength());
        if (length > limit) {
            throw new TooLarge("The body exceeds " + limit + " bytes");
        }
        return readExactly(in, (int) length);
    }

    private List<String> all(String name) {
        final List<String> found = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            if (names.get(i).equalsIgnoreCase(name)) {
                found.add(values.get(i));
            }
        }
        return found;
    }

    /**
     * Reads one line of a head or of a chunked body's framing, bounded like the head.
     *
     * @param in Where to read.
     * @return The line without its end, or {@code null} at the end of the stream.
     * @throws IOException On a read failure or a line past the bound.
     */
    static @Nullable String line(InputStream in) throws IOException {
        final StringBuilder text = new StringBuilder();
        int read;
        while ((read = in.read()) != -1) {
            if (read == '\n') {
                final int end = text.length() - 1;
                if (end >= 0 && text.charAt(end) == '\r') {
                    text.setLength(end);
                }
                return text.toString();
            }
            text.append((char) read);
            if (text.length() > LIMIT) {
                throw new IOException("Request head exceeds " + LIMIT + " bytes");
            }
        }
        return text.isEmpty() ? null : text.toString();
    }

    /** A body larger than the reader takes. */
    public static final class TooLarge extends IOException {

        private static final long serialVersionUID = 1L;

        TooLarge(String message) {
            super(message);
        }
    }

    /** What {@link #contentLength()} answers for a header that is present and unusable. */
    public static final long MALFORMED = -2;

    /**
     * Reads exactly as many bytes as were declared.
     *
     * <p><strong>'As many as arrived' is not the same number.</strong> {@code readNBytes} returns
     * short at end of stream, and a short body used to be forwarded to the provider as if it were
     * whole - a truncated request, sent under this task's credential, answered with an error nobody
     * could explain. A declared length is a promise, and a promise that is not kept is a refusal
     * rather than a smaller request.
     *
     * @param in Where to read.
     * @param length How many bytes were declared.
     * @return Exactly that many bytes.
     * @throws IOException If the stream ends first.
     */
    public static byte[] readExactly(InputStream in, int length) throws IOException {
        final byte[] body = in.readNBytes(length);
        if (body.length != length) {
            throw new IOException(
                    "The body ended after " + body.length + " of " + length + " declared bytes");
        }
        return body;
    }

    /**
     * Reads a body that arrived in chunks into a single array.
     *
     * @param in Stream positioned at the first chunk size.
     * @param limit Largest body accepted, in bytes.
     * @return The body.
     * @throws IOException On a read failure, a malformed chunk, or a body over the limit.
     */
    public static byte[] readChunked(InputStream in, int limit) throws IOException {
        final java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
        while (true) {
            final String header = line(in);
            if (header == null) {
                throw new IOException("Truncated chunked body");
            }
            final int semicolon = header.indexOf(';');
            final String size = (semicolon < 0 ? header : header.substring(0, semicolon)).strip();
            final int length;
            try {
                length = Integer.parseInt(size, 16);
            } catch (NumberFormatException ex) {
                throw new IOException("Malformed chunk size '" + size + "'");
            }
            if (length == 0) {
                // Trailers, then the final blank line. Neither is forwarded.
                String trailer;
                boolean terminated = false;
                while ((trailer = line(in)) != null) {
                    if (trailer.isEmpty()) {
                        terminated = true;
                        break;
                    }
                }
                if (!terminated) {
                    throw new IOException("The chunked body ended without its final blank line");
                }
                return body.toByteArray();
            }
            if (length < 0 || length > limit - body.size()) {
                throw new TooLarge("Chunked body exceeds " + limit + " bytes");
            }
            body.write(readExactly(in, length));
            // The CRLF after a chunk is part of the framing, not decoration: without checking it, a
            // stream that ends mid-chunk or carries the wrong separator was read as a chunk that
            // simply finished, and whatever came next became the following chunk's size.
            final String separator = line(in);
            if (separator == null || !separator.isEmpty()) {
                throw new IOException("A chunk was not followed by the required blank line");
            }
        }
    }

    /**
     * Renders a minimal response, used for everything the proxy answers itself.
     *
     * @param status Status code.
     * @param reason Reason phrase.
     * @param body Body text, sent as {@code application/json}.
     * @return Bytes to write.
     */
    public static byte[] response(int status, String reason, String body) {
        final byte[] payload = body.getBytes(StandardCharsets.UTF_8);
        return ("HTTP/1.1 "
                        + status
                        + " "
                        + reason
                        + "\r\n"
                        + "Content-Type: application/json\r\n"
                        + "Content-Length: "
                        + payload.length
                        + "\r\n"
                        + "Connection: close\r\n\r\n"
                        + body)
                .getBytes(StandardCharsets.UTF_8);
    }
}
