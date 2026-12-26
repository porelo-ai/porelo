package org.fuin.porelo.containers;

import java.io.IOException;
import java.io.InputStream;
import java.util.regex.Pattern;
import org.fuin.porelo.supervisor.HttpHead;

/**
 * The body of one request as it arrives, which ends where the request does. A body that breaks off
 * is a failure and never a shorter one.
 */
final class BodyStream extends InputStream {

    private static final int LONGEST_LINE = 1024;

    private static final Pattern SIZE = Pattern.compile("([0-9A-Fa-f]{1,8})[ \\t]*(;.*)?");

    private final InputStream in;

    private final boolean chunked;

    /** How much is left of the body, or of its chunk. */
    private long left;

    private boolean begun;

    private boolean ended;

    BodyStream(final HttpHead head, final InputStream in) throws IOException {
        head.requireOneFraming();
        this.in = in;
        this.chunked = head.chunked();
        this.left = chunked ? 0 : Math.max(0, head.contentLength());
        this.ended = !chunked && left == 0;
    }

    @Override
    public int read() throws IOException {
        final byte[] one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
    }

    @Override
    public int read(final byte[] buffer, final int offset, final int length) throws IOException {
        if (length == 0) {
            return 0;
        }
        if (!ended && left == 0) {
            chunk();
        }
        if (ended) {
            return -1;
        }
        final int read = in.read(buffer, offset, (int) Math.min(length, left));
        if (read < 0) {
            throw new IOException("The body ended early");
        }
        left -= read;
        ended = !chunked && left == 0;
        return read;
    }

    private void chunk() throws IOException {
        if (begun && !line().isEmpty()) {
            throw new IOException("A chunk is longer than it says");
        }
        begun = true;
        final var size = SIZE.matcher(line());
        if (!size.matches()) {
            throw new IOException("A chunk has no size");
        }
        left = Long.parseLong(size.group(1), 16);
        if (left == 0) {
            int trailers = 0;
            while (!line().isEmpty()) {
                if (++trailers > 16) {
                    throw new IOException("Too much follows the last chunk");
                }
            }
            ended = true;
        }
    }

    private String line() throws IOException {
        final StringBuilder line = new StringBuilder();
        int read;
        while ((read = in.read()) != '\n') {
            if (read < 0 || line.length() > LONGEST_LINE) {
                throw new IOException("The body ended early or cannot be read");
            }
            line.append((char) read);
        }
        final int end = line.length() - 1;
        if (end >= 0 && line.charAt(end) == '\r') {
            line.setLength(end);
        }
        return line.toString();
    }
}
