package org.fuin.porelo.wire;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The UTF-8 paths of {@link Json}: what goes on the wire and what is read from it.
 *
 * <p>Harm guarded: a reply reaches the peer with other bytes than the String writer made, or a
 * message is read into other characters than its text holds, and an item's title, a path or a
 * credential's name arrives changed.
 */
class JsonUtf8Test {

    /** Text as real messages hold it, and the characters only an escape may carry. */
    private static final List<String> TEXTS =
            List.of(
                    "plain",
                    "– “quoted” Größe Ärger \uD83D\uDE80",
                    "line\nend\r\ttab \"q\" \\ /",
                    "\u0000\u001b\u007f\u0085\u00ad\u200d\u2028\u2029\uDB40\uDC01",
                    "\uFFFF\uFFFE é",
                    "");

    private static Map<String, Object> message(final String text) {
        final Map<String, Object> message = new LinkedHashMap<>();
        message.put(text, List.of(text, 1L, 2.5, true, false));
        message.put("none", null);
        return message;
    }

    /** A document's text as its UTF-16 units, so a failure names each one, a lone half too. */
    private static String units(final @Nullable Object document) {
        final StringBuilder out = new StringBuilder();
        for (final char unit : String.valueOf(document).toCharArray()) {
            out.append(String.format("U+%04X ", (int) unit));
        }
        return out.toString().trim();
    }

    private static byte[] document(final ByteBuffer frame) {
        return Arrays.copyOf(frame.array(), frame.limit() - 1);
    }

    @Test
    void aFrameHoldsExactlyTheStringWritersBytesAndItsTerminator() {
        for (final String text : TEXTS) {
            final ByteBuffer frame = Json.writeUtf8(message(text), (byte) 0);

            assertThat(frame.position()).isZero();
            assertThat(frame.get(frame.limit() - 1)).as("the terminator").isZero();
            assertThat(document(frame))
                    .as("%s", text)
                    .isEqualTo(Json.write(message(text)).getBytes(StandardCharsets.UTF_8));
        }
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "lone \uD800 high | \"lone \\ud800 high\"",
                "lone \uDC00 low | \"lone \\udc00 low\"",
                "\uDC00\uD800 | \"\\udc00\\ud800\"",
                "\uD83D\uDE80\uDBFF | \"\uD83D\uDE80\\udbff\""
            })
    void anUnpairedSurrogateIsWrittenAsItsLowerCaseEscapeTheSameOnEveryWriter(
            final String text, final String expected) {
        final StringBuilder appended = new StringBuilder();
        Json.write(text, appended);

        assertThat(Json.write(text)).as("write").isEqualTo(expected);
        assertThat(appended.toString()).as("write into a builder").isEqualTo(expected);
        assertThat(document(Json.writeUtf8(text, (byte) 0)))
                .as("writeUtf8, the same bytes")
                .isEqualTo(expected.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void aSurrogatePairStaysOneCodePointUnescaped() {
        assertThat(Json.write("\uD83D\uDE80")).as("write").isEqualTo("\"\uD83D\uDE80\"");
        assertThat(document(Json.writeUtf8("\uD83D\uDE80", (byte) 0)))
                .as("writeUtf8, the pair's four UTF-8 bytes")
                .isEqualTo(
                        new byte[] {'"', (byte) 0xF0, (byte) 0x9F, (byte) 0x9A, (byte) 0x80, '"'});
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"lone \uD800 high", "lone \uDC00 low", "\uDC00\uD800", "\uD83D\uDE80\uD800"})
    void aLoneSurrogateComesBackUnchangedAsAValueAndAsAKeyOnEveryPath(final String text) {
        final Map<String, Object> document = new LinkedHashMap<>();
        document.put(text, text);
        final String written = Json.write(document);
        final byte[] utf8 = document(Json.writeUtf8(document, (byte) 0));

        final Object parsed = Json.parse(written);
        assertThat(parsed).as("write, then parse: %s", units(parsed)).isEqualTo(document);
        final Object exact = Json.parseExact(written);
        assertThat(exact).as("write, then parseExact: %s", units(exact)).isEqualTo(document);
        final Object bytes = Json.parseExact(utf8, utf8.length);
        assertThat(bytes)
                .as("writeUtf8, then parseExact of the bytes: %s", units(bytes))
                .isEqualTo(document);
    }

    @Test
    void aFrameLargerThanTheFirstBufferIsWrittenWhole() {
        final String large = "Größe – ".repeat(20_000);

        assertThat(document(Json.writeUtf8(large, (byte) 0)))
                .isEqualTo(Json.write(large).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void bytesAreReadAsTheirTextIs() {
        for (final String text : TEXTS) {
            final byte[] bytes = Json.write(message(text)).getBytes(StandardCharsets.UTF_8);

            assertThat(Json.parseExact(bytes, bytes.length))
                    .as("%s", text)
                    .isEqualTo(Json.parseExact(new String(bytes, StandardCharsets.UTF_8)))
                    .isEqualTo(message(text));
        }
    }

    /** Each document as it is written, and what it holds: the expected values written out. */
    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> escaped() {
        return java.util.stream.Stream.of(
                org.junit.jupiter.params.provider.Arguments.of(
                        "\"x\\u00e9\\uD83D\\uDE80y\"", "x\u00e9\uD83D\uDE80y"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "\"lone \\uD800 high\"", "lone \uD800 high"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "\"lone \\uDC00 low\"", "lone \uDC00 low"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "\"pair then lone \\uD83D\\uDE80\\uD800\"",
                        "pair then lone \uD83D\uDE80\uD800"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "\"high then pair \\uD800\\uD801\\uDC00\"",
                        "high then pair \uD800\uD801\uDC00"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "\"high at the end \\uD800\"", "high at the end \uD800"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "\"– “quoted”\\nGröße\\tÄrger 🚀\\n\\\"q\\\" \\\\ \\/ \\b\\f\\r\"",
                        "– “quoted”\nGröße\tÄrger 🚀\n\"q\" \\ / \b\f\r"),
                org.junit.jupiter.params.provider.Arguments.of("\"\\n\"", "\n"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "\"ends in an escape\\n\"", "ends in an escape\n"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "\"\\u00E9\\u00e9\"", "\u00e9\u00e9"));
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("escaped")
    void escapesAreReadFromBytesIntoTheCharactersTheyName(
            final String document, final String held) {
        final byte[] bytes = document.getBytes(StandardCharsets.UTF_8);

        assertThat(Json.parseExact(bytes, bytes.length)).isEqualTo(held);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"\\u12\"", "\"\\u12G4\"", "\"\\u00\u00e9\"", "\"\\x\"", "\"open"})
    void aBrokenEscapeOrAnOpenStringIsRefused(final String document) {
        final byte[] bytes = document.getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> Json.parseExact(bytes, bytes.length))
                .isInstanceOf(JsonException.class);
    }

    @Test
    void bytesThatAreNoUtf8AreReadAsTheReplacementCharacter() {
        final byte[] bytes = {'"', 'a', (byte) 0xC3, '"'};
        final byte[] escaped = {'"', (byte) 0xC3, '\\', 'n', (byte) 0xFF, '"'};

        assertThat(Json.parseExact(bytes, bytes.length)).isEqualTo("a\uFFFD");
        assertThat(Json.parseExact(escaped, escaped.length)).isEqualTo("\uFFFD\n\uFFFD");
    }

    // JSON allows only space, tab, line feed and carriage return between tokens; a document with
    // another space character there is refused by name rather than read as something else.
    @ParameterizedTest
    @ValueSource(strings = {"{\"a\":1}\u3000", "[1,\u20032]", "\u2028[1]"})
    void aSpaceOutsideAsciiBetweenTokensIsRefused(final String document) {
        assertThatThrownBy(() -> Json.parse(document)).isInstanceOf(JsonException.class);
    }

    @Test
    void anEscapedSurrogateWithoutItsPairKeepsIt() {
        final byte[] bytes = "\"a\\uD800b\"".getBytes(StandardCharsets.UTF_8);

        assertThat(Json.parseExact(bytes, bytes.length)).isEqualTo("a\uD800b");
    }

    @Test
    void onlyTheGivenLengthIsRead() {
        final byte[] bytes = "{\"a\":1}\u0000{\"b\":2}".getBytes(StandardCharsets.UTF_8);

        assertThat(Json.parseExact(bytes, 7)).isEqualTo(Map.of("a", 1L));
        assertThatThrownBy(() -> Json.parseExact(bytes, bytes.length + 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Json.parseExact(bytes, 6))
                .as("a document cut short")
                .isInstanceOf(JsonException.class);
    }

    @Test
    void aMultiByteCharacterOutsideAStringIsRefused() {
        final byte[] bytes = "[1,\u00e92]".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> Json.parseExact(bytes, bytes.length))
                .isInstanceOf(JsonException.class);
    }
}
