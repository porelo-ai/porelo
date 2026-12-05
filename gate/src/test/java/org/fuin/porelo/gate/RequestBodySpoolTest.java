package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Spooling a request body within its limits. */
class RequestBodySpoolTest extends GitGateFixture {

    @Test
    void aRequestBodyBeyondItsLimitIsRefusedBeforeItIsHeld() {

        // Read whole, an agent could stream a body of many gigabytes and run its own gate out of
        // memory.
        assertThatThrownBy(
                        () ->
                                RequestBodySpool.bounded(
                                        new java.io.ByteArrayInputStream(new byte[11]), 10))
                .isInstanceOf(java.io.IOException.class)
                .hasMessageContaining("10");
        assertThat(uncheckedBounded(new byte[10], 10)).hasSize(10);
    }

    @Test
    void aCodingThatIsNeitherPlainNorGzipIsRefusedInTheWordsTheGateAlwaysUsed() {
        assertThatThrownBy(
                        () ->
                                RequestBodySpool.spool(
                                        new java.io.ByteArrayInputStream(new byte[1]),
                                        "br",
                                        root.resolve("body")))
                .isInstanceOf(GateException.class)
                .hasMessage("a request with a br body is refused: it cannot be read here");
    }

    @Test
    void aGzipBodyThatDoesNotInflateIsRefusedInTheWordsTheGateAlwaysUsed() {
        assertThatThrownBy(
                        () ->
                                RequestBodySpool.spool(
                                        new java.io.ByteArrayInputStream("not gzip".getBytes()),
                                        "gzip",
                                        root.resolve("body")))
                .isInstanceOf(GateException.class)
                .hasMessageStartingWith("a gzip request body that does not inflate is refused: ");
    }

    @Test
    void aPlainBodyAndAGzipBodyArriveAsTheSameBytes() throws java.io.IOException {
        final byte[] plain = "0000".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        final java.io.ByteArrayOutputStream zipped = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream out = new java.util.zip.GZIPOutputStream(zipped)) {
            out.write(plain);
        }

        RequestBodySpool.spool(new java.io.ByteArrayInputStream(plain), null, root.resolve("a"));
        RequestBodySpool.spool(
                new java.io.ByteArrayInputStream(zipped.toByteArray()), "gzip", root.resolve("b"));

        assertThat(java.nio.file.Files.readAllBytes(root.resolve("a"))).isEqualTo(plain);
        assertThat(java.nio.file.Files.readAllBytes(root.resolve("b"))).isEqualTo(plain);
        assertThat(RequestBodySpool.head(root.resolve("b"))).isEqualTo(plain);
    }
}
