package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests how much of a request head is read before it is refused. */
class HttpHeadTest {

    @Test
    void aHeadOfManyShortLinesIsRefusedPastItsWholeLimit() {
        // Each line is short; together they are past 64 KiB, and no blank line ends them.
        final String head = "GET /corp/a.jar HTTP/1.1\r\n" + "X: a\r\n".repeat(20_000);

        assertThatThrownBy(
                        () ->
                                HttpHead.read(
                                        new ByteArrayInputStream(
                                                head.getBytes(StandardCharsets.US_ASCII))))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds");
    }

    @Test
    void anOrdinaryHeadIsRead() throws IOException {
        final HttpHead head =
                HttpHead.read(
                        new ByteArrayInputStream(
                                "GET /corp/a.jar HTTP/1.1\r\nAccept: */*\r\n\r\n"
                                        .getBytes(StandardCharsets.US_ASCII)));

        assertThat(head).isNotNull();
        assertThat(head.value("accept")).isEqualTo("*/*");
    }

    // Harm: a server that answers by itself takes a request another reader reads otherwise.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "GET /\r\n\r\n",
                "GET  / HTTP/1.1\r\n\r\n",
                "GET / HTTP/1.1 x\r\n\r\n",
                "GET / HTTP/2.0\r\n\r\n",
                "GET / HTTP/1.1\r\nA : b\r\n\r\n",
                "GET / HTTP/1.1\r\nA: b\r\n c\r\n\r\n",
                "GET / HTTP/1.1\r\nA: b\rC: d\r\n\r\n",
                "GET / HTTP/1.1\r\nA: b\r\n"
            })
    void aStrictHeadHasOneReadingAlone(final String head) {
        assertThatThrownBy(() -> HttpHead.readStrict(stream(head))).isInstanceOf(IOException.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Content-Length: 2\r\nContent-Length: 2\r\n",
                "Content-Length: 2\r\nTransfer-Encoding: chunked\r\n",
                "Transfer-Encoding: chunked\r\nTransfer-Encoding: chunked\r\n",
                "Transfer-Encoding: xchunked\r\n",
                "Content-Length: -2\r\n",
                "Content-Length: +2\r\n",
                "Content-Length:\r\n"
            })
    void aStrictBodyHasOneEndAlone(final String framing) throws IOException {
        final HttpHead head = HttpHead.readStrict(stream("POST / HTTP/1.1\r\n" + framing + "\r\n"));

        assertThatThrownBy(() -> head.strictBody(stream("{}"), 10)).isInstanceOf(IOException.class);
    }

    @Test
    void aStrictBodyStopsAtItsEndAndAtItsBound() throws IOException {
        final HttpHead head =
                HttpHead.readStrict(stream("POST / HTTP/1.1\r\nContent-Length: 2\r\n\r\n"));
        final ByteArrayInputStream rest = stream("{}GET");

        assertThat(head.strictBody(rest, 2)).isEqualTo("{}".getBytes(StandardCharsets.US_ASCII));
        assertThat(rest.available()).as("what follows stays unread").isEqualTo(3);
        assertThatThrownBy(() -> head.strictBody(stream("{}"), 1))
                .isInstanceOf(HttpHead.TooLarge.class);
        assertThatThrownBy(() -> head.strictBody(stream("{"), 2)).isInstanceOf(IOException.class);
    }

    private static ByteArrayInputStream stream(final String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.ISO_8859_1));
    }
}
