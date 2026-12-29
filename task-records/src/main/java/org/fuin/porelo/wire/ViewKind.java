package org.fuin.porelo.wire;

import org.jspecify.annotations.Nullable;

/** What the virtual screen a task was made with holds. */
public enum ViewKind {

    /** A screen, for programs with a window. */
    SCREEN("screen"),

    /** A screen, with a browser in the task's image. */
    BROWSER("browser");

    private final String wire;

    ViewKind(final String wire) {
        this.wire = wire;
    }

    /**
     * Returns the word a task's record holds.
     *
     * @return The word.
     */
    public String wire() {
        return wire;
    }

    /**
     * Reads the word of a task's record.
     *
     * @param word The word, or {@code null}.
     * @return What it says, or {@code null} for a task without a screen or a word not known here.
     */
    public static @Nullable ViewKind parse(final @Nullable String word) {
        for (final ViewKind each : values()) {
            if (each.wire.equals(word)) {
                return each;
            }
        }
        return null;
    }
}
