package org.fuin.porelo.app.task;

import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.jspecify.annotations.Nullable;

/** What a start names, "" for what it leaves out. */
public final class StartNames {

    private StartNames() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the task a start names.
     *
     * @param asked The start.
     * @return Its name, "" when it named none.
     */
    public static String named(final StartRequest asked) {
        return text(asked.task());
    }

    /**
     * Returns the repository a start names.
     *
     * @param asked The start.
     * @return Its key or full name, "" when it named none.
     */
    public static String repository(final StartRequest asked) {
        return text(asked.repository());
    }

    static String text(final @Nullable String value) {
        return value == null ? "" : value;
    }

    static @Nullable String orNull(final @Nullable String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    static boolean on(final @Nullable Boolean flag) {
        return Boolean.TRUE.equals(flag);
    }
}
