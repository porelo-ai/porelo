package org.fuin.porelo.wire.varlink;

import java.util.Arrays;
import org.fuin.porelo.wire.Json;
import org.jspecify.annotations.Nullable;

/**
 * What was read from a peer and not yet taken as a message: appended to at its end, searched for
 * the NUL that ends a message only from where the last search stopped, so a reply arriving in many
 * reads costs time and memory in proportion to its size, never to its size times its reads.
 *
 * <p>Its methods hold its own monitor, so a watching thread may append while the connection's
 * thread takes a message; a caller needing several calls as one holds the monitor itself.
 */
final class ReceiveBuffer {

    /** What a buffer keeps when it is empty again after a large message. */
    private static final int KEPT = 8192;

    private byte[] bytes = new byte[KEPT];

    private int length;

    /** Bytes before this index hold no NUL. */
    private int scanned;

    synchronized void append(final byte[] source, final int offset, final int count) {
        if (count > bytes.length - length) {
            bytes = Arrays.copyOf(bytes, Math.max(bytes.length * 2, length + count));
        }
        System.arraycopy(source, offset, bytes, length, count);
        length += count;
    }

    synchronized int size() {
        return length;
    }

    /**
     * Finds where the first whole message ends.
     *
     * @return The index of its NUL, or {@code -1} when no whole message is there yet.
     */
    synchronized int messageEnd() {
        for (int i = scanned; i < length; i++) {
            if (bytes[i] == 0) {
                return i;
            }
        }
        scanned = length;
        return -1;
    }

    /**
     * Takes the message that ends at a NUL {@link #messageEnd()} found, and its NUL.
     *
     * <p>The message is parsed where it lies, with no copy of its own, and is gone afterwards even
     * when it is no JSON.
     *
     * @param end The index of the NUL.
     * @return The message's JSON value, numbers as {@link Json#parseExact(byte[], int)} reads them.
     */
    synchronized @Nullable Object take(final int end) {
        try {
            return Json.parseExact(bytes, end);
        } finally {
            drop(end);
        }
    }

    private void drop(final int end) {
        final int rest = length - end - 1;
        if (bytes.length > KEPT && rest <= KEPT) {
            // A large message's room is given back, so an idle connection holds only a little.
            final byte[] smaller = new byte[KEPT];
            System.arraycopy(bytes, end + 1, smaller, 0, rest);
            bytes = smaller;
        } else {
            System.arraycopy(bytes, end + 1, bytes, 0, rest);
        }
        length = rest;
        scanned = 0;
    }

    @Override
    public String toString() {
        return "ReceiveBuffer[" + size() + " bytes]";
    }
}
