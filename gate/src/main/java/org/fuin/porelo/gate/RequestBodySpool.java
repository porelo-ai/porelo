package org.fuin.porelo.gate;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;

/** Copies a request body to a file within the limits of its size and of what it inflates to. */
final class RequestBodySpool {

    private RequestBodySpool() {}

    /**
     * The most of a push's start read into memory to find its commands: they are a line per ref.
     */
    static final int HEAD_LIMIT = 1024 * 1024;

    /**
     * Copies a request body to a file as it arrives, inflating gzip, within the limits; never
     * holding it whole.
     *
     * @param in The body.
     * @param encoding Its {@code Content-Encoding}, or {@code null}.
     * @param into The file.
     * @throws IOException If it cannot be written, or is larger than the limit.
     * @throws GateException If the coding is not one this reads.
     */
    static void spool(
            final InputStream in,
            final @org.jspecify.annotations.Nullable String encoding,
            final Path into)
            throws IOException {
        final String coding = encoding == null ? "" : encoding.strip();
        final boolean plain = coding.isEmpty() || "identity".equalsIgnoreCase(coding);
        if (!plain && !"gzip".equalsIgnoreCase(coding) && !"x-gzip".equalsIgnoreCase(coding)) {
            throw new GateException(
                    "a request with a " + encoding + " body is refused: it cannot be read here");
        }
        final InputStream bounded =
                new LimitedInputStream(
                        in,
                        BODY_LIMIT,
                        "a request larger than " + BODY_LIMIT + " bytes is refused");
        try (InputStream body =
                        plain
                                ? bounded
                                : new LimitedInputStream(
                                        new java.util.zip.GZIPInputStream(bounded),
                                        INFLATED_LIMIT,
                                        "a compressed request inflating beyond "
                                                + INFLATED_LIMIT
                                                + " bytes is refused");
                OutputStream out = java.nio.file.Files.newOutputStream(into)) {
            body.transferTo(out);
        } catch (java.util.zip.ZipException ex) {
            throw new GateException(
                    "a gzip request body that does not inflate is refused: " + ex.getMessage(), ex);
        }
    }

    /**
     * Returns the start of a spooled request, where a push names its refs.
     *
     * @param body The spooled request.
     * @return Up to {@link #HEAD_LIMIT} bytes of it.
     * @throws IOException If it cannot be read.
     */
    static byte[] head(final Path body) throws IOException {
        try (InputStream in = java.nio.file.Files.newInputStream(body)) {
            return in.readNBytes(HEAD_LIMIT);
        }
    }

    /** Counts what passes and stops at a limit, so nothing beyond it is ever written down. */
    private static final class LimitedInputStream extends java.io.FilterInputStream {

        private final long limit;

        private final String refusal;

        private long read;

        LimitedInputStream(final InputStream in, final long limit, final String refusal) {
            super(in);
            this.limit = limit;
            this.refusal = refusal;
        }

        @Override
        public int read() throws IOException {
            final int one = super.read();
            if (one >= 0) {
                count(1);
            }
            return one;
        }

        @Override
        public int read(final byte[] buffer, final int offset, final int length)
                throws IOException {
            final int many = super.read(buffer, offset, length);
            if (many > 0) {
                count(many);
            }
            return many;
        }

        private void count(final long more) throws IOException {
            read += more;
            if (read > limit) {
                throw new IOException(refusal);
            }
        }
    }

    /**
     * The most a request body may hold: a push's pack, which is the work of one task, never this.
     */
    static final long BODY_LIMIT = 1024L * 1024 * 1024;

    /**
     * Reads a request body up to a limit, refusing one beyond it before holding it.
     *
     * @param in The body.
     * @param limit The most it may hold.
     * @return Its bytes.
     * @throws IOException If it is larger, or cannot be read.
     */
    static byte[] bounded(InputStream in, long limit) throws IOException {
        final byte[] read = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, limit + 1));
        if (read.length > limit) {
            throw new IOException("a request larger than " + limit + " bytes is refused");
        }
        return read;
    }

    /**
     * The most a compressed request may inflate to: a fetch's negotiation is kilobytes, never this.
     */
    static final int INFLATED_LIMIT = 64 * 1024 * 1024;

    /**
     * Returns a request body as git reads it.
     *
     * <p><strong>git compresses a fetch's negotiation</strong> ({@code Content-Encoding: gzip})
     * once it is larger than a kilobyte - a task with a few dozen commits of its own the gate has
     * not seen. Handed to git as it came, the fetch failed: "the remote end hung up unexpectedly"
     * (measured 2026-09-30). So gzip is inflated here, up to {@link #INFLATED_LIMIT}; any other
     * coding is refused, since neither git nor a push's refs can be read from it.
     *
     * @param body The body as it arrived.
     * @param encoding Its {@code Content-Encoding}, or {@code null}.
     * @return The body git reads.
     * @throws GateException If the coding is not one this reads, or it inflates beyond the limit.
     */
    static byte[] decoded(byte[] body, @org.jspecify.annotations.Nullable String encoding) {
        if (encoding == null
                || encoding.isBlank()
                || "identity".equalsIgnoreCase(encoding.strip())) {
            return body;
        }
        if (!"gzip".equalsIgnoreCase(encoding.strip())
                && !"x-gzip".equalsIgnoreCase(encoding.strip())) {
            throw new GateException(
                    "a request with a " + encoding + " body is refused: it cannot be read here");
        }
        try (InputStream in =
                new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(body))) {
            final byte[] inflated = in.readNBytes(INFLATED_LIMIT + 1);
            if (inflated.length > INFLATED_LIMIT) {
                throw new GateException(
                        "a compressed request inflating beyond "
                                + INFLATED_LIMIT
                                + " bytes is refused");
            }
            return inflated;
        } catch (IOException ex) {
            throw new GateException(
                    "a gzip request body that does not inflate is refused: " + ex.getMessage(), ex);
        }
    }
}
