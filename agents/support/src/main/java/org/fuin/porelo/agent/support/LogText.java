package org.fuin.porelo.agent.support;

import org.jspecify.annotations.Nullable;

/**
 * Shapes what an agent's output says into a line of the task log: one line, of bounded length, and
 * nothing in it that could pass for a line of its own or act on a terminal.
 */
public final class LogText {

    /**
     * How many code points a part of a line keeps: long enough for a sentence or a provider's
     * refusal, short enough to stay one line.
     */
    public static final int LIMIT = 300;

    /** Ends a text that was cut. */
    public static final String CUT = "…";

    /** How a flag written as text counts as set. */
    public enum TrueText {

        /** Only the exact text {@code true}. */
        EXACT,

        /** {@code true} in any case, with blanks around it. */
        ANY_CASE
    }

    private LogText() {}

    /**
     * Folds a text onto one line, so a line break in it - a Unicode separator included - cannot
     * pass for a line of the log, and drops the invisible marks that turn text around and every
     * control character, so no escape sequence reaches a terminal.
     *
     * @param text The text.
     * @return The text on one line, stripped.
     */
    public static String oneLine(final String text) {
        return text.replaceAll("\\p{Cf}", "")
                .replaceAll("[\\s\\u0085\\u2028\\u2029]+", " ")
                .replaceAll("\\p{Cc}", "")
                .strip();
    }

    /**
     * Cuts a text after {@link #LIMIT} code points and marks the cut, so a character outside the
     * BMP is never split.
     *
     * @param text The text.
     * @return The text, or its first {@link #LIMIT} code points followed by {@link #CUT}.
     */
    public static String cut(final String text) {
        return cut(text, LIMIT);
    }

    /**
     * Cuts a text after a number of code points and marks the cut, so a character outside the BMP
     * is never split.
     *
     * @param text The text.
     * @param limit How many code points are kept; at least one.
     * @return The text, or its first {@code limit} code points followed by {@link #CUT}.
     */
    public static String cut(final String text, final int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("A cut keeps at least one code point: " + limit);
        }
        return text.codePointCount(0, text.length()) > limit
                ? text.substring(0, text.offsetByCodePoints(0, limit)) + CUT
                : text;
    }

    /**
     * Returns the first line of a text that is not blank, stripped.
     *
     * @param text The text.
     * @return The line, or {@code null} when every line is blank.
     */
    public static @Nullable String firstLine(final String text) {
        for (final String line : text.split("\\R")) {
            if (!line.isBlank()) {
                return line.strip();
            }
        }
        return null;
    }

    /**
     * Tells whether a field marks something as set: {@link Boolean#TRUE}, or the text {@code true}
     * as the form given accepts it.
     *
     * @param value The field's value.
     * @param form Which texts count as {@code true}.
     * @return Whether it is set.
     */
    public static boolean marked(final @Nullable Object value, final TrueText form) {
        if (Boolean.TRUE.equals(value)) {
            return true;
        }
        if (!(value instanceof String text)) {
            return false;
        }
        return switch (form) {
            case EXACT -> "true".equals(text);
            case ANY_CASE -> "true".equalsIgnoreCase(text.strip());
        };
    }
}
