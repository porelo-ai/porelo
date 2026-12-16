package org.fuin.porelo.wire;

import org.jspecify.annotations.Nullable;

/**
 * How the words of a program Porelo finds at run time - an agent, a build tool, a transport - are
 * shown in a message: made printable and bounded, so what such a program calls itself never steers
 * a terminal or fills a log.
 */
public final class AdapterWords {

    /** The most characters of a program's text a message shows. */
    public static final int MOST = 512;

    private AdapterWords() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Makes a text printable and bounded.
     *
     * @param text The text, possibly a program's own.
     * @return It with every control character, C1 control and bidirectional override replaced by a
     *     space, and cut with {@code ...} past {@link #MOST} characters.
     */
    public static String shown(final String text) {
        final StringBuilder plain = new StringBuilder(Math.min(text.length(), MOST + 1));
        for (int i = 0; i < text.length() && plain.length() <= MOST; i++) {
            final char c = text.charAt(i);
            // The bidirectional overrides and isolates, by number: written as characters they hide
            // what a reader sees.
            final boolean steering =
                    Character.isISOControl(c)
                            || (c >= 0x202a && c <= 0x202e)
                            || (c >= 0x2066 && c <= 0x2069);
            plain.append(steering ? ' ' : c);
        }
        return plain.length() > MOST ? plain.substring(0, MOST - 3) + "..." : plain.toString();
    }

    /**
     * Makes every text in a described structure printable and bounded.
     *
     * @param value A value made of maps, lists and scalars, such as a description's {@code
     *     asMap()}.
     * @return The same structure with each text, and each key, as {@link #shown(String)} shows it.
     */
    public static @Nullable Object shownAll(final @Nullable Object value) {
        if (value instanceof String text) {
            return shown(text);
        }
        if (value instanceof java.util.Map<?, ?> map) {
            return shownMap(map);
        }
        if (value instanceof java.util.List<?> list) {
            return list.stream().map(AdapterWords::shownAll).toList();
        }
        return value;
    }

    /**
     * Makes every text in a described map printable and bounded.
     *
     * @param map A description's {@code asMap()}, or a part of it.
     * @return A map with each key and each text inside as {@link #shown(String)} shows it.
     */
    public static java.util.Map<String, @Nullable Object> shownMap(final java.util.Map<?, ?> map) {
        final java.util.Map<String, @Nullable Object> plain = new java.util.LinkedHashMap<>();
        map.forEach((key, each) -> plain.put(shown(String.valueOf(key)), shownAll(each)));
        return plain;
    }
}
