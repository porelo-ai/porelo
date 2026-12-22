package org.fuin.porelo.ecosystem.api;

import java.util.regex.Pattern;

/** What every answer of a plugin is held to: its words made plain, its places checked. */
final class Wire {

    private static final Pattern UNPRINTABLE = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]+");

    private Wire() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Makes a plugin's words fit for a diagnostic: control and format characters, which steer a
     * terminal or reorder what it shows, become a space, and the length is bounded.
     *
     * @param words What it said.
     * @param most The longest result.
     * @return The words.
     */
    static String plain(final String words, final int most) {
        final String plain = UNPRINTABLE.matcher(words).replaceAll(" ");
        return plain.length() <= most ? plain : plain.substring(0, most - 3) + "...";
    }

    /**
     * Checks where something was read: a file relative to the directory or the home, never absolute
     * unless the machine wrote it, never with {@code ..}, and a line only with a file.
     *
     * @param what What it is, for the message.
     * @param file The file, "" for none.
     * @param line The line.
     * @param machine Whether neither the person nor the checkout wrote it.
     * @throws IllegalArgumentException When the place may not stand so.
     */
    static void checkPlace(
            final String what, final String file, final int line, final boolean machine) {
        if (file.isEmpty() ? !machine : file.isBlank()) {
            throw new IllegalArgumentException(what + " needs a file");
        }
        if (file.startsWith("/") && !machine) {
            throw new IllegalArgumentException(what + " has an absolute file");
        }
        if (java.util.Arrays.asList(file.split("/")).contains("..")) {
            throw new IllegalArgumentException(what + " has a file with ..");
        }
        if (line < 0 || (file.isEmpty() && line != 0)) {
            throw new IllegalArgumentException(what + " has line " + line);
        }
    }
}
