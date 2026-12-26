package org.fuin.porelo.app.certify;

/**
 * Makes text that came from elsewhere safe to print on one line: a host's output, or the purpose
 * and the words for the work a key's release carries.
 */
public final class Printable {

    /** Every control, format, surrogate, line or paragraph separator character. */
    private static final java.util.regex.Pattern UNPRINTABLE =
            java.util.regex.Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");

    private Printable() {}

    /**
     * Replaces every control, format, surrogate, line or paragraph separator character with {@code
     * ?}, so the text can neither move the cursor, hide what follows nor break the line.
     *
     * @param text The text, as it came.
     * @return The text to print.
     */
    public static String text(final String text) {
        return UNPRINTABLE.matcher(text).replaceAll("?");
    }
}
