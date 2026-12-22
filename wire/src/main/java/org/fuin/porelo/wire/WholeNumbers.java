package org.fuin.porelo.wire;

import java.util.OptionalInt;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;

/** Whole numbers of a record, read exactly and never cut from a fraction. */
public final class WholeNumbers {

    private WholeNumbers() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Reads a whole number exactly, as {@link org.fuin.porelo.contracts.base.Json#parseExact} gives
     * one as a {@link Long} and anything else as a {@link Double}.
     *
     * @param value The value read.
     * @return It, empty for a fraction or no number at all.
     */
    public static OptionalLong whole(final @Nullable Object value) {
        return value instanceof Long
                        || value instanceof Integer
                        || value instanceof Short
                        || value instanceof Byte
                ? OptionalLong.of(((Number) value).longValue())
                : OptionalLong.empty();
    }

    /**
     * Reads a whole number that fits an int exactly.
     *
     * @param value The value read.
     * @return It, empty as {@link #whole} is or when it lies past an int's bounds.
     */
    public static OptionalInt wholeInt(final @Nullable Object value) {
        final OptionalLong whole = whole(value);
        return whole.isPresent()
                        && whole.getAsLong() >= Integer.MIN_VALUE
                        && whole.getAsLong() <= Integer.MAX_VALUE
                ? OptionalInt.of((int) whole.getAsLong())
                : OptionalInt.empty();
    }

    /**
     * Reads a recorded whole number that may be absent, refusing one that is there and is no whole
     * number within an int, never reading it as the default.
     *
     * @param value The value read, {@code null} when the record does not carry it.
     * @param field The field's name, for the refusal.
     * @param absent What an absent value stands for.
     * @return The number, or {@code absent} when {@code value} is {@code null}.
     * @throws IllegalArgumentException Naming the field, when it is present and no whole int.
     */
    public static int wholeIntOr(
            final @Nullable Object value, final String field, final int absent) {
        if (value == null) {
            return absent;
        }
        return wholeInt(value)
                .orElseThrow(
                        () ->
                                new IllegalArgumentException(
                                        field + " is no whole number within an int: " + value));
    }
}
