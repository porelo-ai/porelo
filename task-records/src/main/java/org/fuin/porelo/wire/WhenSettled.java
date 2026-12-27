package org.fuin.porelo.wire;

import org.jspecify.annotations.Nullable;

/**
 * What becomes of a task that was started to end by itself, once its agent has ended and nothing of
 * it is held or waiting any more.
 */
public enum WhenSettled {
    /** It is stopped and kept. */
    STOP("stop"),
    /** It is stopped and removed, unless it holds work that never reached the gate. */
    REMOVE("remove");

    private final String wire;

    WhenSettled(final String wire) {
        this.wire = wire;
    }

    /**
     * Returns the word a task's profile records.
     *
     * @return The word.
     */
    public String wire() {
        return wire;
    }

    /**
     * Reads a recorded word.
     *
     * @param word The word, or {@code null} when none is recorded.
     * @return What it says, or {@code null} for none and for one this version does not know: such a
     *     task is left as it is.
     */
    public static @Nullable WhenSettled parse(final @Nullable String word) {
        for (final WhenSettled each : values()) {
            if (each.wire.equals(word)) {
                return each;
            }
        }
        return null;
    }
}
