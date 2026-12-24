package org.fuin.porelo.supervisor;

import java.util.Locale;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Reads a host name, in the one form names are compared in. */
public final class HostName {

    /** The longest name DNS holds, written out. */
    private static final int LONGEST = 253;

    private static final Pattern NAME =
            Pattern.compile(
                    "[A-Za-z0-9_](?:[A-Za-z0-9_-]{0,61}[A-Za-z0-9_])?"
                            + "(?:\\.[A-Za-z0-9_](?:[A-Za-z0-9_-]{0,61}[A-Za-z0-9_])?)*");

    /** A last label that has the system read the whole as an IPv4 address, in any of its forms. */
    private static final Pattern NUMBER = Pattern.compile("(?:.*\\.)?(?:[0-9]+|0[xX][0-9A-Fa-f]*)");

    private HostName() {}

    /**
     * Returns a name in lower case without its last dot.
     *
     * @param text What was sent.
     * @return The name, or {@code null} for anything that is no host name, an address among them.
     */
    public static @Nullable String plain(String text) {
        final String name = text.endsWith(".") ? text.substring(0, text.length() - 1) : text;
        if (name.length() > LONGEST
                || !NAME.matcher(name).matches()
                || NUMBER.matcher(name).matches()) {
            return null;
        }
        return name.toLowerCase(Locale.ROOT);
    }
}
