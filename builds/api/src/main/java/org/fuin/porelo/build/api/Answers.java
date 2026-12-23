package org.fuin.porelo.build.api;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** The checks an adapter's answer record makes on its parts before it crosses the socket. */
final class Answers {

    private Answers() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Refuses a missing or blank text.
     *
     * @param value The text.
     * @param name What it is, for the message.
     * @return The text.
     * @throws IllegalArgumentException When it is missing or blank.
     */
    static String required(final @Nullable String value, final String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("an answer without its " + name);
        }
        return value;
    }

    /**
     * Refuses a pull request's number that is not positive.
     *
     * @param number The number, or {@code null} where the adapter does not say.
     * @throws IllegalArgumentException When it is not positive.
     */
    static void number(final @Nullable Long number) {
        if (number != null && number < 1) {
            throw new IllegalArgumentException("a pull request's number is not positive");
        }
    }

    /**
     * Refuses a blank cursor: absent means the last page, so an empty one would read again.
     *
     * @param cursor The cursor, or {@code null}.
     * @return It.
     * @throws IllegalArgumentException When it is blank.
     */
    static @Nullable String cursor(final @Nullable String cursor) {
        if (cursor != null && cursor.isBlank()) {
            throw new IllegalArgumentException("a blank cursor; the last page has none");
        }
        return cursor;
    }

    /**
     * Copies a list, refusing a missing one.
     *
     * @param <T> Its elements.
     * @param values The list.
     * @param name What it is, for the message.
     * @return An unmodifiable copy.
     * @throws IllegalArgumentException When it is missing.
     */
    static <T> List<T> list(final @Nullable List<T> values, final String name) {
        if (values == null) {
            throw new IllegalArgumentException("an answer without its " + name);
        }
        return List.copyOf(values);
    }
}
