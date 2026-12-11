package org.fuin.porelo.app;

/** Reads Java source text for the source scans: one comment stripper that knows every literal. */
final class JavaSource {

    private static final String TEXT_BLOCK = "\"\"\"";

    private JavaSource() {}

    /**
     * The source with its comments taken out and its literals left as they are. A {@code //} or a
     * {@code /*} inside a string, a character or a text block opens no comment, and a backslash
     * keeps the next character from closing the literal. A line comment leaves its line break, a
     * {@code \r\n} whole; a block comment leaves the line breaks it spans, so a line keeps its
     * number, or one space when it spans none, so the code on both sides of it stays apart, as Java
     * reads it. A string or character literal that is not closed ends at its line break.
     *
     * @param source The source text.
     * @return The code without comments.
     */
    static String withoutComments(final String source) {
        final StringBuilder code = new StringBuilder(source.length());
        int at = 0;
        while (at < source.length()) {
            final char c = source.charAt(at);
            if (source.startsWith(TEXT_BLOCK, at)) {
                at = copyLiteral(source, at, TEXT_BLOCK, code);
            } else if (c == '"' || c == '\'') {
                at = copyLiteral(source, at, String.valueOf(c), code);
            } else if (source.startsWith("//", at)) {
                while (at < source.length() && !lineBreak(source.charAt(at))) {
                    at++;
                }
            } else if (source.startsWith("/*", at)) {
                final int close = source.indexOf("*/", at + 2);
                final int end = close < 0 ? source.length() : close + 2;
                final int breaks = code.length();
                for (int i = at; i < end; i++) {
                    if (lineBreak(source.charAt(i))) {
                        code.append(source.charAt(i));
                    }
                }
                if (code.length() == breaks) {
                    code.append(' ');
                }
                at = end;
            } else {
                code.append(c);
                at++;
            }
        }
        return code.toString();
    }

    private static boolean lineBreak(final char c) {
        return c == '\n' || c == '\r';
    }

    /**
     * Copies a literal from its opening delimiter to its closing one and returns where it ends. A
     * string or character literal also ends before a line break, which the caller then reads.
     */
    private static int copyLiteral(
            final String source,
            final int start,
            final String delimiter,
            final StringBuilder code) {
        final boolean block = delimiter.equals(TEXT_BLOCK);
        int at = start + delimiter.length();
        while (at < source.length()
                && !source.startsWith(delimiter, at)
                && (block || source.charAt(at) != '\n')) {
            at += source.charAt(at) == '\\' && at + 1 < source.length() ? 2 : 1;
        }
        if (source.startsWith(delimiter, at)) {
            at += delimiter.length();
        }
        code.append(source, start, at);
        return at;
    }
}
