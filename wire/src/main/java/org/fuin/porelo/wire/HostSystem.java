package org.fuin.porelo.wire;

import java.io.File;
import java.util.Locale;

/** The system a program runs on, where Porelo's own code has a way of its own for each. */
public enum HostSystem {

    /** Linux, and what is none of the others. */
    LINUX,

    /** macOS. */
    MACOS,

    /** Windows. */
    WINDOWS;

    /**
     * Returns the system this program runs on.
     *
     * @return The system.
     */
    public static HostSystem current() {
        return of(System.getProperty("os.name", ""));
    }

    /** Reads the system out of the name Java gives it. */
    static HostSystem of(final String name) {
        final String small = name.toLowerCase(Locale.ROOT);
        if (small.startsWith("windows")) {
            return WINDOWS;
        }
        return small.startsWith("mac") ? MACOS : LINUX;
    }

    /**
     * Returns the file that is empty to read and keeps nothing.
     *
     * @return The file.
     */
    public File nullDevice() {
        return new File(this == WINDOWS ? "NUL" : "/dev/null");
    }
}
