package org.fuin.porelo.supervisor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A stream of server-sent events that hands an event on only once it was read as a whole and
 * judged: byte for byte, with another message, or not at all. A comment goes on as it arrives.
 */
final class McpEvents extends InputStream {

    /** What judges the events. */
    interface Reader {

        /**
         * Hears of an event's id, before the event goes on.
         *
         * @param id The id.
         */
        void id(String id);

        /**
         * Checks an event or a comment as it came, before anything of it goes on or is judged.
         *
         * @param raw Its bytes.
         * @throws IOException If it may not go on, which ends the stream.
         */
        void arrived(byte[] raw) throws IOException;

        /**
         * Judges an event's message.
         *
         * @param data All data lines of the event, joined.
         * @return The same array to pass the event on as it came, another message in its place, or
         *     {@code null} for none.
         * @throws IOException If the message cannot be read, which ends the stream.
         */
        byte @Nullable [] message(byte[] data) throws IOException;

        /** Hears that everything judged so far was handed on: its reader asks for more. */
        void given();

        /** Hears that the stream ended by itself and all of it was handed on. */
        void ended();
    }

    private static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    private final InputStream in;

    private final Reader reader;

    private final int limit;

    private final byte[] chunk = new byte[8192];

    /** What may be read by the task. */
    private byte[] ready;

    private int at;

    private final ByteArrayOutputStream passed = new ByteArrayOutputStream();

    /** The current event as it came, its lines, and the line that is not whole yet. */
    private final ByteArrayOutputStream raw = new ByteArrayOutputStream();

    private final List<byte[]> others = new ArrayList<>();

    private final ByteArrayOutputStream data = new ByteArrayOutputStream();

    private boolean hasData;

    private final ByteArrayOutputStream line = new ByteArrayOutputStream();

    private boolean afterReturn;

    private boolean first = true;

    private boolean ended;

    /**
     * Creates the stream.
     *
     * @param in The server's events.
     * @param opening Events that go ahead of them.
     * @param reader What judges each.
     * @param limit The largest event, in bytes.
     */
    McpEvents(final InputStream in, final byte[] opening, final Reader reader, final int limit) {
        this.in = in;
        this.ready = opening;
        this.reader = reader;
        this.limit = limit;
    }

    @Override
    public int read() throws IOException {
        final byte[] one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
    }

    @Override
    public int read(final byte[] buffer, final int offset, final int length) throws IOException {
        if (length == 0) {
            return 0;
        }
        while (at == ready.length) {
            reader.given();
            if (ended) {
                reader.ended();
                return -1;
            }
            final int read = in.read(chunk);
            if (read < 0) {
                ended = true;
                if (line.size() > 0) {
                    endOfLine();
                }
                dispatch();
            } else {
                take(read);
            }
            ready = passed.toByteArray();
            passed.reset();
            at = 0;
        }
        final int count = Math.min(length, ready.length - at);
        System.arraycopy(ready, at, buffer, offset, count);
        at += count;
        return count;
    }

    /** Only what was judged: more may be on its way, and nobody can say whether it goes on. */
    @Override
    public int available() {
        return ready.length - at;
    }

    @Override
    public void close() throws IOException {
        in.close();
    }

    private void take(final int length) throws IOException {
        for (int each = 0; each < length; each++) {
            final byte next = chunk[each];
            final boolean secondHalf = afterReturn && next == '\n';
            afterReturn = next == '\r';
            if (secondHalf) {
                // The line ended at its carriage return already, perhaps with its whole event.
                (raw.size() == 0 ? passed : raw).write(next);
                continue;
            }
            raw.write(next);
            if (raw.size() > limit) {
                throw new McpExchange.Refused(
                        502,
                        -32603,
                        "the MCP server sent an event larger than " + limit + " bytes");
            }
            if (next == '\n' || next == '\r') {
                endOfLine();
            } else {
                line.write(next);
            }
        }
    }

    private void endOfLine() throws IOException {
        byte[] whole = line.toByteArray();
        line.reset();
        if (first) {
            first = false;
            if (whole.length >= BOM.length
                    && java.util.Arrays.equals(whole, 0, BOM.length, BOM, 0, BOM.length)) {
                whole = java.util.Arrays.copyOfRange(whole, BOM.length, whole.length);
            }
        }
        if (whole.length == 0) {
            dispatch();
            return;
        }
        if (whole[0] == ':' && others.isEmpty() && !hasData) {
            reader.arrived(raw.toByteArray());
            passed.writeBytes(raw.toByteArray());
            raw.reset();
            return;
        }
        int colon = 0;
        while (colon < whole.length && whole[colon] != ':') {
            colon++;
        }
        final String field = new String(whole, 0, colon, StandardCharsets.UTF_8);
        final int value =
                Math.min(
                        whole.length,
                        colon + (colon + 1 < whole.length && whole[colon + 1] == ' ' ? 2 : 1));
        if (field.equals("data")) {
            if (hasData) {
                data.write('\n');
            }
            hasData = true;
            data.write(whole, value, whole.length - value);
            return;
        }
        if (field.equals("id")) {
            reader.id(new String(whole, value, whole.length - value, StandardCharsets.UTF_8));
        }
        others.add(whole);
    }

    private void dispatch() throws IOException {
        reader.arrived(raw.toByteArray());
        final byte[] message = data.toByteArray();
        final byte[] judged = message.length == 0 ? message : reader.message(message);
        if (judged == message) {
            passed.writeBytes(raw.toByteArray());
        } else {
            for (final byte[] other : others) {
                passed.writeBytes(other);
                passed.write('\n');
            }
            if (judged != null) {
                passed.writeBytes(event(judged));
            } else {
                passed.write('\n');
            }
        }
        raw.reset();
        data.reset();
        hasData = false;
        others.clear();
    }

    /**
     * Returns a message as an event of its own.
     *
     * @param message The message, on one line.
     * @return The event.
     */
    static byte[] event(final byte[] message) {
        final ByteArrayOutputStream event = new ByteArrayOutputStream();
        event.writeBytes("data: ".getBytes(StandardCharsets.UTF_8));
        event.writeBytes(message);
        event.writeBytes("\n\n".getBytes(StandardCharsets.UTF_8));
        return event.toByteArray();
    }
}
