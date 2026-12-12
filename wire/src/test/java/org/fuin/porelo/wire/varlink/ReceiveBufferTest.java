package org.fuin.porelo.wire.varlink;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.fuin.porelo.wire.JsonException;
import org.junit.jupiter.api.Test;

/**
 * Harm guarded: a message whose end falls on a read's edge is lost, merged with the next one or
 * read twice, and a call's answer goes to the wrong question or never arrives.
 */
class ReceiveBufferTest {

    private final ReceiveBuffer buffer = new ReceiveBuffer();

    private void read(final String text) {
        final byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        buffer.append(bytes, 0, bytes.length);
    }

    @Test
    void aNulThatArrivesAsTheFirstByteOfAReadEndsTheMessageBeforeIt() {
        read("{\"first\":1}");
        assertThat(buffer.messageEnd()).as("no end yet").isEqualTo(-1);

        // The second message is shorter than the first, so a search that went on from where the
        // first one's ended would pass its end.
        read("\u0000{\"b\":2}\u0000");

        assertThat(buffer.take(buffer.messageEnd())).isEqualTo(Map.of("first", 1L));
        assertThat(buffer.messageEnd()).isEqualTo("{\"b\":2}".length());
        assertThat(buffer.take(buffer.messageEnd())).isEqualTo(Map.of("b", 2L));
        assertThat(buffer.messageEnd()).isEqualTo(-1);
        assertThat(buffer.size()).isZero();
    }

    @Test
    void aFrameThatEndsExactlyAtAReadsEndIsTakenOnceAndTheNextReadStartsAfresh() {
        read("{\"a\":1}\u0000");

        assertThat(buffer.take(buffer.messageEnd())).isEqualTo(Map.of("a", 1L));
        assertThat(buffer.messageEnd()).isEqualTo(-1);

        read("{\"b\":2}");
        assertThat(buffer.messageEnd()).isEqualTo(-1);
        read("\u0000");

        assertThat(buffer.take(buffer.messageEnd())).isEqualTo(Map.of("b", 2L));
        assertThat(buffer.size()).isZero();
    }

    @Test
    void aCharacterSplitBetweenTwoReadsIsReadWhole() {
        final byte[] bytes = "{\"t\":\"Größe 🚀\"}\u0000".getBytes(StandardCharsets.UTF_8);
        final int inside = "{\"t\":\"Gr".length() + 1;

        buffer.append(bytes, 0, inside);
        assertThat(buffer.messageEnd()).isEqualTo(-1);
        buffer.append(bytes, inside, bytes.length - inside);

        assertThat(buffer.take(buffer.messageEnd())).isEqualTo(Map.of("t", "Größe 🚀"));
    }

    @Test
    void aMessageLargerThanTheBufferArrivingInManyReadsIsTakenWholeAndWhatFollowsIsKept() {
        final String large = "{\"t\":\"" + "x".repeat(100_000) + "\"}";
        final byte[] bytes = (large + "\u0000{\"b\":2}").getBytes(StandardCharsets.UTF_8);
        for (int at = 0; at < bytes.length; at += 8192) {
            buffer.append(bytes, at, Math.min(8192, bytes.length - at));
        }

        assertThat(buffer.take(buffer.messageEnd())).isEqualTo(Map.of("t", "x".repeat(100_000)));
        assertThat(buffer.size()).isEqualTo("{\"b\":2}".length());
        read("\u0000");
        assertThat(buffer.take(buffer.messageEnd())).isEqualTo(Map.of("b", 2L));
    }

    @Test
    void aMessageThatIsNoJsonIsRefusedAndGoneSoTheNextOneIsRead() {
        read("{not json\u0000{\"b\":2}\u0000");

        assertThatThrownBy(() -> buffer.take(buffer.messageEnd()))
                .isInstanceOf(JsonException.class);
        assertThat(buffer.take(buffer.messageEnd())).isEqualTo(Map.of("b", 2L));
    }
}
