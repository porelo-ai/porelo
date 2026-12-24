package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * An event that arrives in pieces. Harm: a list of tools whose event is cut by the network is
 * judged in part or not at all, and is missing in the task's journal.
 */
class McpEventsTest {

    private static final String EVENT =
            "id: e1\r\ndata: {\"result\":{\"tools\":[\r\ndata: {\"name\":\"read_a\"}\r\ndata: ]}}\r\n\r\n";

    private static final String MESSAGE = "{\"result\":{\"tools\":[\n{\"name\":\"read_a\"}\n]}}";

    @Test
    void anEventIsJudgedOnceAndWholeWhereverItsReadsAreCut() throws IOException {
        final byte[] event = EVENT.getBytes(StandardCharsets.UTF_8);
        for (int cut = 1; cut < event.length; cut++) {
            final Pieces pieces =
                    new Pieces(
                            Arrays.copyOfRange(event, 0, cut),
                            Arrays.copyOfRange(event, cut, event.length));
            assertRead(pieces, "cut after " + cut + " bytes");
            assertThat(pieces.reads).as("both pieces came in reads of their own").isEqualTo(2);
        }
    }

    @Test
    void anEventIsJudgedOnceAndWholeWhenEachByteComesAlone() throws IOException {
        final byte[] event = EVENT.getBytes(StandardCharsets.UTF_8);
        final byte[][] bytes = new byte[event.length][];
        for (int at = 0; at < event.length; at++) {
            bytes[at] = new byte[] {event[at]};
        }
        final Pieces pieces = new Pieces(bytes);

        assertRead(pieces, "byte by byte");
        assertThat(pieces.reads).as("each byte came in a read of its own").isEqualTo(event.length);
    }

    private static void assertRead(final Pieces pieces, final String how) throws IOException {
        final List<String> judged = new ArrayList<>();
        final List<String> ids = new ArrayList<>();
        final McpEvents.Reader reader =
                new McpEvents.Reader() {
                    @Override
                    public void id(final String id) {
                        ids.add(id);
                    }

                    @Override
                    public void arrived(final byte[] raw) {
                        // Nothing to check here.
                    }

                    @Override
                    public byte[] message(final byte[] data) {
                        judged.add(new String(data, StandardCharsets.UTF_8));
                        return data;
                    }

                    @Override
                    public void given() {
                        // Nothing to note here.
                    }

                    @Override
                    public void ended() {
                        // Nothing to note here.
                    }
                };
        final String passed;
        try (McpEvents events = new McpEvents(pieces, new byte[0], reader, 4096)) {
            passed = new String(events.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThat(judged).as("the messages judged, %s", how).containsExactly(MESSAGE);
        assertThat(ids).as("the ids heard, %s", how).containsExactly("e1");
        assertThat(passed).as("what went on, %s", how).isEqualTo(EVENT);
    }

    /** Gives one piece a read, as a network does. */
    private static final class Pieces extends InputStream {

        private final Deque<byte[]> left = new ArrayDeque<>();

        private int reads;

        Pieces(final byte[]... pieces) {
            left.addAll(List.of(pieces));
        }

        @Override
        public int read() {
            throw new UnsupportedOperationException("read in pieces alone");
        }

        @Override
        public int read(final byte[] buffer, final int offset, final int length) {
            final byte[] piece = left.poll();
            if (piece == null) {
                return -1;
            }
            reads++;
            System.arraycopy(piece, 0, buffer, offset, piece.length);
            return piece.length;
        }
    }
}
