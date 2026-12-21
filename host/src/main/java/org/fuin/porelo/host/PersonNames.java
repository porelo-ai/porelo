package org.fuin.porelo.host;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** A person's chosen name, as their organization card gives it. */
final class PersonNames {
    private static final Pattern DISPLAY = Pattern.compile("[^\\p{Cc}\\p{Cf}@:]{1,64}");

    private PersonNames() {}

    /**
     * Returns a chosen name trimmed, if it is one.
     *
     * @param value What the card says.
     * @return It, or {@code null} for anything but text of 1 to 64 characters without control or
     *     format characters, '@' or ':'.
     */
    static @Nullable String display(@Nullable Object value) {
        if (!(value instanceof String text)) {
            return null;
        }
        final String name = text.strip();
        return DISPLAY.matcher(name).matches() ? name : null;
    }
}
