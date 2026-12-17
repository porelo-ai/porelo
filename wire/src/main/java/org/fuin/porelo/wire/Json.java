package org.fuin.porelo.wire;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A minimal JSON reader and writer for the sidecar file.
 *
 * <p>Hand-written because this module must stay free of dependencies: it is the only code shared
 * with the statically linked hook binaries, and every library it pulled in would either enlarge
 * those binaries or, if it used the Foreign Function &amp; Memory API anywhere, stop them linking
 * at all.
 *
 * <p>It supports objects, arrays, strings, numbers, booleans and null - the whole of the sidecar
 * schema and nothing else. It is not a general-purpose parser and should not become one.
 *
 * <p>It reads UTF-8 bytes and writes them: a document read from a peer is parsed where it lies,
 * each string made once from its own bytes, and a document for a peer is written straight as UTF-8,
 * so a large message never passes through a {@code String} of its own.
 *
 * <p>Between tokens it takes only ASCII whitespace, which holds JSON's four (space, tab, line feed,
 * carriage return); a space character outside ASCII there, such as U+3000, is refused with its
 * offset in bytes.
 */
public final class Json {

    private final byte[] data;

    /** Where the document ends in {@link #data}. */
    private final int end;

    private int position;

    private final boolean decimals;

    private final boolean numberTypes;

    /** Numbers as a varlink peer sent them: a Long where whole, else a Double. */
    private final boolean exact;

    /** JSON's number grammar, compiled once rather than for every number read. */
    private static final java.util.regex.Pattern NUMBER =
            java.util.regex.Pattern.compile("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?");

    private static final java.util.regex.Pattern INTEGER =
            java.util.regex.Pattern.compile("-?(0|[1-9][0-9]*)");

    private Json(byte[] data, int end, boolean decimals, boolean numberTypes, boolean exact) {
        this.data = data;
        this.end = end;
        this.decimals = decimals;
        this.numberTypes = numberTypes;
        this.exact = exact;
    }

    private static Json of(String text, boolean decimals, boolean numberTypes, boolean exact) {
        final byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return new Json(bytes, bytes.length, decimals, numberTypes, exact);
    }

    /**
     * Parses a JSON document.
     *
     * @param text The document.
     * @return A {@link Map}, {@link List}, {@link String}, {@link Double}, {@link Boolean} or
     *     {@code null}.
     * @throws JsonException If the text is not well-formed JSON.
     */
    public static @Nullable Object parse(String text) {
        return of(text, false, false, false).document();
    }

    /** Parses with exact decimal numbers so rewriting a request cannot round its values. */
    public static @Nullable Object parseDecimals(String text) {
        return of(text, true, false, false).document();
    }

    /**
     * Parses integer tokens as {@link java.math.BigInteger} and tokens containing a fraction or
     * exponent as {@link Double}. Use when a persisted schema distinguishes an integer from a
     * whole-valued floating-point number. Other values are read as by {@link #parse(String)}.
     */
    public static @Nullable Object parseNumberTypes(String text) {
        return of(text, true, true, false).document();
    }

    /**
     * Parses with numbers as a varlink peer sent them.
     *
     * @param text The document.
     * @return As {@link #parse}, with numbers as {@link Long} or {@link Double}.
     * @throws JsonException If the text is not well-formed JSON.
     */
    public static @Nullable Object parseExact(String text) {
        return of(text, true, false, true).document();
    }

    /**
     * Parses UTF-8 bytes with numbers as a varlink peer sent them, where they lie.
     *
     * @param utf8 Holds the document from its start.
     * @param length How many bytes of it are the document.
     * @return As {@link #parseExact(String)}.
     * @throws JsonException If the bytes are not well-formed JSON.
     */
    public static @Nullable Object parseExact(byte[] utf8, int length) {
        if (length < 0 || length > utf8.length) {
            throw new IllegalArgumentException("length " + length + " of " + utf8.length);
        }
        // One pass: each number is made exact where it is read, so no second tree is built.
        return new Json(utf8, length, true, false, true).document();
    }

    /** No field this code reads needs a number this long; a longer one costs only time to read. */
    static final int LONGEST_DECIMAL = 400;

    private static final java.math.BigDecimal LONG_MIN =
            java.math.BigDecimal.valueOf(Long.MIN_VALUE);

    private static final java.math.BigDecimal LONG_MAX =
            java.math.BigDecimal.valueOf(Long.MAX_VALUE);

    // A whole number in a long's range is a Long, exact; anything else is what a plain parse reads,
    // a Double, refused where no double holds it.
    private static Number exactNumber(java.math.BigDecimal number) {
        if ((number.signum() == 0 || number.stripTrailingZeros().scale() <= 0)
                && number.compareTo(LONG_MIN) >= 0
                && number.compareTo(LONG_MAX) <= 0) {
            return Long.valueOf(number.longValueExact());
        }
        final double floating = number.doubleValue();
        if (Double.isInfinite(floating)) {
            throw new JsonException("A number no double can hold: '" + number + "'");
        }
        return Double.valueOf(floating);
    }

    private @Nullable Object document() {
        skipWhitespace();
        final Object value = readValue();
        skipWhitespace();
        if (position < end) {
            throw error("Trailing content");
        }
        return value;
    }

    /**
     * Writes a value as JSON.
     *
     * @param value A {@link Map}, {@link List}, {@link CharSequence}, {@link Number}, {@link
     *     Boolean} or {@code null}.
     * @return The document, without a trailing newline.
     */
    public static String write(@Nullable Object value) {
        final StringBuilder out = new StringBuilder();
        writeValue(new Chars(out), value);
        return out.toString();
    }

    /**
     * Writes a value into a buffer the caller owns.
     *
     * <p>Exists for the vault. {@link #write(Object)} hands back a {@code String}, which for the
     * vault's document is every credential it holds in plaintext, immutable and impossible to
     * clear. A caller that owns the buffer can overwrite it once the bytes have been encrypted.
     *
     * @param value Value to write.
     * @param out Where to write it.
     */
    public static void write(@Nullable Object value, StringBuilder out) {
        writeValue(new Chars(out), value);
    }

    /**
     * Writes a value straight as UTF-8, followed by one byte that ends it, as a frame goes on the
     * wire.
     *
     * <p>An unpaired surrogate, which UTF-8 cannot hold, is written as its escape, a backslash,
     * {@code u} and four lower-case hex digits, as {@link #write(Object)} writes it, so both give
     * the same bytes.
     *
     * @param value As {@link #write(Object)} takes it.
     * @param terminator The byte after the document.
     * @return The document and its terminator, ready to be read from its start.
     */
    public static ByteBuffer writeUtf8(@Nullable Object value, byte terminator) {
        final Utf8 out = new Utf8();
        writeValue(out, value);
        out.add(terminator);
        return ByteBuffer.wrap(out.bytes, 0, out.length);
    }

    /** Where a document is written: characters, or UTF-8 bytes. */
    private sealed interface Out permits Chars, Utf8 {

        /** Writes a character below 128. */
        void ascii(char c);

        /** Writes a code point that needs no escape. */
        void codePoint(int codePoint);

        default void ascii(String text) {
            for (int i = 0; i < text.length(); i++) {
                ascii(text.charAt(i));
            }
        }
    }

    private record Chars(StringBuilder out) implements Out {

        @Override
        public void ascii(char c) {
            out.append(c);
        }

        @Override
        public void ascii(String text) {
            out.append(text);
        }

        @Override
        public void codePoint(int codePoint) {
            out.appendCodePoint(codePoint);
        }
    }

    /** A growable UTF-8 buffer. */
    private static final class Utf8 implements Out {

        private byte[] bytes = new byte[8192];

        private int length;

        private void room(int count) {
            if (count > bytes.length - length) {
                bytes = Arrays.copyOf(bytes, Math.max(bytes.length * 2, length + count));
            }
        }

        void add(byte b) {
            room(1);
            bytes[length++] = b;
        }

        @Override
        public void ascii(char c) {
            room(1);
            bytes[length++] = (byte) c;
        }

        @Override
        public void codePoint(int codePoint) {
            room(4);
            if (codePoint < 0x80) {
                bytes[length++] = (byte) codePoint;
            } else if (codePoint < 0x800) {
                bytes[length++] = (byte) (0xC0 | codePoint >> 6);
                bytes[length++] = (byte) (0x80 | codePoint & 0x3F);
            } else if (codePoint < 0x10000) {
                if (Character.isSurrogate((char) codePoint)) {
                    throw new IllegalStateException(
                            "A lone surrogate reached the UTF-8 writer unescaped");
                }
                bytes[length++] = (byte) (0xE0 | codePoint >> 12);
                bytes[length++] = (byte) (0x80 | codePoint >> 6 & 0x3F);
                bytes[length++] = (byte) (0x80 | codePoint & 0x3F);
            } else {
                bytes[length++] = (byte) (0xF0 | codePoint >> 18);
                bytes[length++] = (byte) (0x80 | codePoint >> 12 & 0x3F);
                bytes[length++] = (byte) (0x80 | codePoint >> 6 & 0x3F);
                bytes[length++] = (byte) (0x80 | codePoint & 0x3F);
            }
        }
    }

    private static void writeValue(Out out, @Nullable Object value) {
        switch (value) {
            case null -> out.ascii("null");
            case Map<?, ?> map -> {
                out.ascii('{');
                boolean first = true;
                for (final Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!first) {
                        out.ascii(',');
                    }
                    first = false;
                    writeString(out, String.valueOf(entry.getKey()));
                    out.ascii(':');
                    writeValue(out, entry.getValue());
                }
                out.ascii('}');
            }
            case List<?> list -> {
                out.ascii('[');
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) {
                        out.ascii(',');
                    }
                    writeValue(out, list.get(i));
                }
                out.ascii(']');
            }
            case CharSequence text -> writeString(out, text.toString());
            case Boolean flag -> out.ascii(flag ? "true" : "false");
            case Number number -> out.ascii(number.toString());
            default -> throw new JsonException("Cannot write a " + value.getClass().getName());
        }
    }

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private static void writeString(Out out, String value) {
        out.ascii('"');
        for (int i = 0; i < value.length(); ) {
            final char unit = value.charAt(i);
            if (unit >= 0x20 && unit < 0x7F && unit != '"' && unit != '\\') {
                // Printable ASCII, the bulk of every document, needs no look at its type.
                out.ascii(unit);
                i++;
                continue;
            }
            final int c = value.codePointAt(i);
            i += Character.charCount(c);
            switch (c) {
                case '"' -> out.ascii("\\\"");
                case '\\' -> out.ascii("\\\\");
                case '\n' -> out.ascii("\\n");
                case '\r' -> out.ascii("\\r");
                case '\t' -> out.ascii("\\t");
                default -> {
                    final int type = Character.getType(c);
                    // A lone surrogate is the only surrogate codePointAt returns alone: escaped, it
                    // reaches a reader as the text held it, where UTF-8 has no form for it.
                    if (type == Character.CONTROL
                            || type == Character.FORMAT
                            || type == Character.SURROGATE
                            || type == Character.LINE_SEPARATOR
                            || type == Character.PARAGRAPH_SEPARATOR) {
                        for (final char escaped : Character.toChars(c)) {
                            out.ascii('\\');
                            out.ascii('u');
                            out.ascii(HEX[escaped >> 12 & 0xF]);
                            out.ascii(HEX[escaped >> 8 & 0xF]);
                            out.ascii(HEX[escaped >> 4 & 0xF]);
                            out.ascii(HEX[escaped & 0xF]);
                        }
                    } else {
                        out.codePoint(c);
                    }
                }
            }
        }
        out.ascii('"');
    }

    /**
     * How deep objects and arrays may nest: nothing Porelo reads comes near it, and recursion
     * beyond it overflows.
     */
    private static final int MAX_DEPTH = 256;

    private int depth;

    private @Nullable Object readValue() {
        if (position >= end) {
            throw error("Unexpected end of input");
        }
        final char c = at(position);
        if ((c == '{' || c == '[') && ++depth > MAX_DEPTH) {
            // Refused as bad input: a message of brackets well inside its size limit overflowed the
            // stack, and no caller that catches bad input as a RuntimeException ever saw it.
            throw error("Nested deeper than " + MAX_DEPTH);
        }
        try {
            return value(c);
        } finally {
            if (c == '{' || c == '[') {
                depth--;
            }
        }
    }

    private @Nullable Object value(char c) {
        return switch (c) {
            case '{' -> readObject();
            case '[' -> readArray();
            case '"' -> readString();
            case 't' -> readKeyword("true", Boolean.TRUE);
            case 'f' -> readKeyword("false", Boolean.FALSE);
            case 'n' -> readKeyword("null", null);
            default -> readNumber();
        };
    }

    private Map<String, Object> readObject() {
        final Map<String, Object> map = new LinkedHashMap<>();
        expect('{');
        skipWhitespace();
        if (peek() == '}') {
            position++;
            return map;
        }
        while (true) {
            skipWhitespace();
            final String key = readString();
            skipWhitespace();
            expect(':');
            skipWhitespace();
            if (map.containsKey(key)) {
                throw error("Duplicate key '" + key + "'");
            }
            if (map.put(key, readValue()) != null) {
                // A duplicate key would let a second value quietly win. In a file that tells a
                // fail-closed hook what to do, that is not a formatting curiosity.
                throw error("Duplicate key '" + key + "'");
            }
            skipWhitespace();
            final char next = next();
            if (next == '}') {
                return map;
            }
            if (next != ',') {
                throw error("Expected ',' or '}'");
            }
        }
    }

    private List<Object> readArray() {
        final List<Object> list = new ArrayList<>();
        expect('[');
        skipWhitespace();
        if (peek() == ']') {
            position++;
            return list;
        }
        while (true) {
            skipWhitespace();
            list.add(readValue());
            skipWhitespace();
            final char next = next();
            if (next == ']') {
                return list;
            }
            if (next != ',') {
                throw error("Expected ',' or ']'");
            }
        }
    }

    private String readString() {
        expect('"');
        final int start = position;
        while (true) {
            if (position >= end) {
                throw error("Unterminated string");
            }
            final byte b = data[position];
            if (b == '"') {
                // No escape: the string is made once, straight from its bytes.
                final String value =
                        new String(data, start, position - start, StandardCharsets.UTF_8);
                position++;
                return value;
            }
            if (b == '\\') {
                return readEscaped(start);
            }
            position++;
        }
    }

    /** The unescaped bytes of the string being read, kept for the next one. */
    private byte[] unescaped = new byte[256];

    // A quote or backslash byte is never inside a UTF-8 sequence, so the bytes between escapes are
    // whole characters: they are copied as they are, each escape written in their place as UTF-8,
    // and the string is made once from the result.
    private String readEscaped(int start) {
        int length = 0;
        int from = start;
        while (true) {
            if (position >= end) {
                throw error("Unterminated string");
            }
            final byte b = data[position];
            if (b != '"' && b != '\\') {
                position++;
                continue;
            }
            final int run = position - from;
            if (run + 4 > unescaped.length - length) {
                unescaped =
                        Arrays.copyOf(unescaped, Math.max(unescaped.length * 2, length + run + 4));
            }
            System.arraycopy(data, from, unescaped, length, run);
            length += run;
            position++;
            if (b == '"') {
                return new String(unescaped, 0, length, StandardCharsets.UTF_8);
            }
            final char escape = next();
            final int character =
                    switch (escape) {
                        case '"' -> '"';
                        case '\\' -> '\\';
                        case '/' -> '/';
                        case 'b' -> '\b';
                        case 'f' -> '\f';
                        case 'n' -> '\n';
                        case 'r' -> '\r';
                        case 't' -> '\t';
                        case 'u' -> unicodeEscape();
                        default -> throw error("Unknown escape '\\" + escape + "'");
                    };
            if (character < 0) {
                // A surrogate no pair completes, which no UTF-8 holds: read as characters.
                position = start;
                return readEscapedChars(start);
            }
            length = encode(character, length);
            from = position;
        }
    }

    // A code point from \\u escapes, a pair of them joined; -1 for a surrogate without its pair.
    private int unicodeEscape() {
        final char unit = hex4();
        if (!Character.isSurrogate(unit)) {
            return unit;
        }
        if (Character.isHighSurrogate(unit)
                && end - position >= 6
                && data[position] == '\\'
                && data[position + 1] == 'u') {
            final int after = position;
            position += 2;
            final char low = hex4();
            if (Character.isLowSurrogate(low)) {
                return Character.toCodePoint(unit, low);
            }
            position = after;
        }
        return -1;
    }

    private char hex4() {
        if (position + 4 > end) {
            throw error("Truncated unicode escape");
        }
        int unit = 0;
        for (int i = 0; i < 4; i++) {
            final int digit = Character.digit(at(position + i), 16);
            if (digit < 0) {
                throw error(
                        "Not a unicode escape: '\\u"
                                + new String(data, position, 4, StandardCharsets.UTF_8)
                                + "'");
            }
            unit = unit << 4 | digit;
        }
        position += 4;
        return (char) unit;
    }

    /** Writes a code point as UTF-8 at an index of {@link #unescaped}, room for four bytes made. */
    private int encode(int codePoint, int at) {
        int length = at;
        if (codePoint < 0x80) {
            unescaped[length++] = (byte) codePoint;
        } else if (codePoint < 0x800) {
            unescaped[length++] = (byte) (0xC0 | codePoint >> 6);
            unescaped[length++] = (byte) (0x80 | codePoint & 0x3F);
        } else if (codePoint < 0x10000) {
            unescaped[length++] = (byte) (0xE0 | codePoint >> 12);
            unescaped[length++] = (byte) (0x80 | codePoint >> 6 & 0x3F);
            unescaped[length++] = (byte) (0x80 | codePoint & 0x3F);
        } else {
            unescaped[length++] = (byte) (0xF0 | codePoint >> 18);
            unescaped[length++] = (byte) (0x80 | codePoint >> 12 & 0x3F);
            unescaped[length++] = (byte) (0x80 | codePoint >> 6 & 0x3F);
            unescaped[length++] = (byte) (0x80 | codePoint & 0x3F);
        }
        return length;
    }

    // Kept for a string holding a surrogate without its pair, which only characters can hold.
    private String readEscapedChars(int start) {
        final StringBuilder value = new StringBuilder(position - start + 16);
        int run = start;
        while (true) {
            if (position >= end) {
                throw error("Unterminated string");
            }
            final byte b = data[position];
            if (b == '"') {
                appendRun(value, run, position);
                position++;
                return value.toString();
            }
            if (b != '\\') {
                position++;
                continue;
            }
            appendRun(value, run, position);
            position++;
            final char escape = next();
            switch (escape) {
                case '"' -> value.append('"');
                case '\\' -> value.append('\\');
                case '/' -> value.append('/');
                case 'b' -> value.append('\b');
                case 'f' -> value.append('\f');
                case 'n' -> value.append('\n');
                case 'r' -> value.append('\r');
                case 't' -> value.append('\t');
                case 'u' -> value.append(hex4());
                default -> throw error("Unknown escape '\\" + escape + "'");
            }
            run = position;
        }
    }

    private void appendRun(StringBuilder value, int from, int to) {
        for (int i = from; i < to; i++) {
            if (data[i] < 0) {
                value.append(new String(data, from, to - from, StandardCharsets.UTF_8));
                return;
            }
        }
        for (int i = from; i < to; i++) {
            value.append((char) data[i]);
        }
    }

    private @Nullable Object readKeyword(String keyword, @Nullable Object value) {
        if (end - position < keyword.length()) {
            throw error("Expected '" + keyword + "'");
        }
        for (int i = 0; i < keyword.length(); i++) {
            if (data[position + i] != keyword.charAt(i)) {
                throw error("Expected '" + keyword + "'");
            }
        }
        position += keyword.length();
        return value;
    }

    private Number readNumber() {
        final int start = position;
        while (position < end && "+-.eE0123456789".indexOf(at(position)) >= 0) {
            position++;
        }
        if (start == position) {
            throw error("Expected a value");
        }
        // Only ASCII bytes were taken, so each is its own character.
        final String lexical =
                new String(data, start, position - start, StandardCharsets.ISO_8859_1);
        try {
            if (decimals) {
                if (lexical.length() > LONGEST_DECIMAL) throw error("Number too long");
                if (!NUMBER.matcher(lexical).matches()) throw error("Invalid number");
                final java.math.BigDecimal number = new java.math.BigDecimal(lexical);
                if (Math.abs((long) number.scale()) > 1024) throw error("Decimal scale too large");
                if (exact) {
                    return exactNumber(number);
                }
                if (numberTypes) {
                    if (INTEGER.matcher(lexical).matches()) {
                        return number.toBigIntegerExact();
                    }
                    final Double floating = Double.valueOf(lexical);
                    if (floating.isInfinite() || floating.isNaN()) {
                        throw error("A number no double can hold");
                    }
                    return floating;
                }
                return number;
            }
            final Double number = Double.valueOf(lexical);
            if (number.isInfinite() || number.isNaN()) {
                // Read as Infinity, it was written back as the bare word, which no reader takes for
                // JSON.
                throw error("A number no double can hold: '" + lexical + "'");
            }
            return number;
        } catch (NumberFormatException ex) {
            throw error("Not a number: '" + lexical + "'");
        }
    }

    /**
     * The byte at an index as a character: itself below 128, and above it a character that is no
     * JSON token, so a byte inside a multi-byte sequence never passes for one.
     */
    private char at(int index) {
        final byte b = data[index];
        return b >= 0 ? (char) b : '�';
    }

    private void skipWhitespace() {
        while (position < end && Character.isWhitespace(at(position))) {
            position++;
        }
    }

    private char peek() {
        if (position >= end) {
            throw error("Unexpected end of input");
        }
        return at(position);
    }

    private char next() {
        final char c = peek();
        position++;
        return c;
    }

    private void expect(char expected) {
        if (next() != expected) {
            position--;
            throw error("Expected '" + expected + "'");
        }
    }

    private JsonException error(String message) {
        return new JsonException(message + " at offset " + position);
    }
}
