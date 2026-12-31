package org.fuin.porelo.app.task;

import org.jspecify.annotations.Nullable;

/** The name a start's caller gives a task for a person to read: one line, never taken by a call. */
public final class ReadableName {

    /** The most characters one may have. */
    static final int MOST = 100;

    /** Utility class. */
    private ReadableName() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Says why a name cannot be shown as it is given; it is never cut.
     *
     * @param name The name, as given.
     * @return The reason, or {@code null} when it can.
     */
    public static @Nullable String refusal(final String name) {
        if (name.isEmpty()) {
            return "is empty";
        }
        if (name.codePointCount(0, name.length()) > MOST) {
            return "is longer than " + MOST + " characters";
        }
        if (name.codePoints().anyMatch(ReadableName::breaksTheLine)) {
            return "holds a control character or a line break";
        }
        return null;
    }

    private static boolean breaksTheLine(final int each) {
        return Character.isISOControl(each)
                || Character.getType(each) == Character.LINE_SEPARATOR
                || Character.getType(each) == Character.PARAGRAPH_SEPARATOR;
    }
}
