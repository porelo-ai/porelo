package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import org.fuin.porelo.supervisor.HttpHead;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A request's body as a stream, which ends where the request does. */
class BodyStreamTest {

    private static HttpHead head(final String name, final String value) {
        return new HttpHead("PUT", "/", List.of(name), List.of(value));
    }

    private static String read(final HttpHead head, final InputStream in) throws IOException {
        return new String(new BodyStream(head, in).readAllBytes());
    }

    private static InputStream in(final String text) {
        return new ByteArrayInputStream(text.getBytes());
    }

    @Test
    void nothingAfterTheBodyIsRead() throws IOException {
        final InputStream counted = in("markerNEXT");
        assertThat(read(head("Content-Length", "6"), counted)).isEqualTo("marker");
        assertThat(counted.readAllBytes()).asString().isEqualTo("NEXT");

        final InputStream chunked = in("3\r\nmar\r\n3;x=y\r\nker\r\n0\r\nA: b\r\n\r\nNEXT");
        assertThat(read(head("Transfer-Encoding", "chunked"), chunked)).isEqualTo("marker");
        assertThat(chunked.readAllBytes()).asString().isEqualTo("NEXT");
        assertThat(read(head("Host", "x"), in("NEXT"))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"6\r\nmar", "3\r\nmarker\r\n0\r\n\r\n", "3\r\nmar\r\n", "x\r\n", "-1\r\n"})
    void aBodyInChunksThatBreaksOffIsAFailure(final String body) {
        // Harm: half an archive is taken as a whole one.
        assertThatThrownBy(() -> read(head("Transfer-Encoding", "chunked"), in(body)))
                .isInstanceOf(IOException.class);
    }

    @Test
    void aCountedBodyThatBreaksOffIsAFailure() {
        assertThatThrownBy(() -> read(head("Content-Length", "9"), in("marker")))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("early");
    }
}
