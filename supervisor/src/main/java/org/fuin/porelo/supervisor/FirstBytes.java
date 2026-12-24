package org.fuin.porelo.supervisor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Keeps what is read of a connection's first message, up to a bound. */
final class FirstBytes extends InputStream {

    /** The most that is taken, in bytes. */
    static final int LIMIT = 64 * 1024;

    private final InputStream in;

    private final ByteArrayOutputStream taken = new ByteArrayOutputStream();

    FirstBytes(InputStream in) {
        this.in = in;
    }

    @Override
    public int read() throws IOException {
        final byte[] one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
    }

    @Override
    public int read(byte[] into, int offset, int length) throws IOException {
        if (length > 0 && taken.size() >= LIMIT) {
            throw new Refusal("its first message is larger than " + LIMIT / 1024 + " KiB");
        }
        final int read = in.read(into, offset, Math.min(length, LIMIT - taken.size()));
        if (read > 0) {
            taken.write(into, offset, read);
        }
        return read;
    }

    /**
     * Returns what was read.
     *
     * @return The bytes.
     */
    byte[] taken() {
        return taken.toByteArray();
    }
}
