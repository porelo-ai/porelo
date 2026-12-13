package org.fuin.porelo.app.base;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.fuin.porelo.wire.varlink.VarlinkNumbers;
import org.jspecify.annotations.Nullable;

/**
 * Reads the fields of a request as a caller sent them: the one place a request record's reading
 * turns a sent value into a field.
 *
 * <p>Each reader is lenient: a text that is absent or of another type reads as "", a flag that is
 * not {@code true} reads as false, an optional text or flag that is absent or of another type reads
 * as {@code null}. A reader that refuses a wrong value says so, and refuses it with {@link
 * BadRequest} naming the field.
 */
public final class RequestFields {

    private RequestFields() {}

    /**
     * Reads a text field, "" when it is absent or not a string.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value, or "".
     */
    public static String text(final Map<String, Object> fields, final String name) {
        return fields.get(name) instanceof String string ? string : "";
    }

    /**
     * Reads an optional text field, {@code null} when it is absent or not a string.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value, or {@code null}.
     */
    public static @Nullable String optionalText(
            final Map<String, Object> fields, final String name) {
        return fields.get(name) instanceof String string ? string : null;
    }

    /**
     * Reads an optional text field that must be a string when it is sent.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value, or {@code null} when it was not sent.
     * @throws BadRequest For a value that is no string.
     */
    public static @Nullable String textOrNothing(
            final Map<String, Object> fields, final String name) {
        final Object value = fields.get(name);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String string)) {
            throw new BadRequest(name);
        }
        return string;
    }

    /**
     * Reads an optional text field whose presence counts: {@code null} only when it was not sent,
     * "" when it was sent as anything but a string.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value, "" for one of another type, or {@code null} when it was not sent.
     */
    public static @Nullable String textIfSent(final Map<String, Object> fields, final String name) {
        return fields.get(name) == null ? null : text(fields, name);
    }

    /**
     * Reads a text field that is given only as a string that is not blank.
     *
     * <p>Distinct from {@link #text}, which answers "": here no value means "the default one",
     * while an empty name is a name nothing matches.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value, or {@code null}.
     */
    public static @Nullable String absent(final Map<String, Object> fields, final String name) {
        return fields.get(name) instanceof String string && !string.isBlank() ? string : null;
    }

    /**
     * Reads an optional text field as {@code null} rather than as the empty string.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value, or {@code null} when it was absent, empty or not a string.
     */
    public static @Nullable String empty(final Map<String, Object> fields, final String name) {
        final String value = text(fields, name);
        return value.isEmpty() ? null : value;
    }

    /**
     * Reads a text field that becomes an argument of another program - a URL, an upstream, a host -
     * refusing one that would be read there as an option.
     *
     * <p>git and ssh-keyscan take these as positional arguments, and a value starting with a dash
     * is an option to them: {@code --upload-pack=...} is a command git runs.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value, or "" when absent.
     * @throws BadRequest For a value that starts with a dash.
     */
    public static String address(final Map<String, Object> fields, final String name) {
        return address(text(fields, name), name);
    }

    /**
     * Judges a text already read that becomes an argument of another program, as {@link
     * #address(Map, String)} does, for a record that judges it only where its method does.
     *
     * @param value The text read.
     * @param name The field it was read from.
     * @return The value.
     * @throws BadRequest For a value that starts with a dash.
     */
    public static String address(final String value, final String name) {
        if (value.startsWith("-")) {
            throw new BadRequest(name);
        }
        return value;
    }

    /**
     * Reads a flag, false when it is anything but {@code true}.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value, or false.
     */
    public static boolean flag(final Map<String, Object> fields, final String name) {
        return Boolean.TRUE.equals(fields.get(name));
    }

    /**
     * Reads an optional flag, {@code null} when it is absent or not a boolean.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value, or {@code null}.
     */
    public static @Nullable Boolean optionalFlag(
            final Map<String, Object> fields, final String name) {
        return fields.get(name) instanceof Boolean value ? value : null;
    }

    /**
     * Reads a whole number that must be sent, never cutting one to it.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value.
     * @throws BadRequest For a value that is absent or no whole number.
     */
    public static long number(final Map<String, Object> fields, final String name) {
        return VarlinkNumbers.whole(fields.get(name)).orElseThrow(() -> new BadRequest(name));
    }

    /**
     * Reads an optional whole number, never cutting one to it.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value, or {@code null} when it was not sent.
     * @throws BadRequest For a value that is sent and is no whole number.
     */
    public static @Nullable Long optionalNumber(
            final Map<String, Object> fields, final String name) {
        return fields.get(name) == null ? null : number(fields, name);
    }

    /**
     * Reads an optional whole number within an int, never cutting one to it.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value, or {@code null} when it was not sent.
     * @throws BadRequest For a value that is sent and is no whole number within an int.
     */
    public static @Nullable Integer optionalInt(
            final Map<String, Object> fields, final String name) {
        final Object value = fields.get(name);
        if (value == null) {
            return null;
        }
        return VarlinkNumbers.wholeInt(value).orElseThrow(() -> new BadRequest(name));
    }

    /**
     * Refuses a call that carries a field its method does not take.
     *
     * @param fields What the call carried.
     * @param known The fields the method takes.
     * @throws BadRequest Naming the first field, in the order of their names, that is not known.
     */
    public static void onlyKnown(final Map<String, Object> fields, final Set<String> known) {
        for (final String name : new TreeSet<>(fields.keySet())) {
            if (!known.contains(name)) {
                throw new BadRequest(name);
            }
        }
    }

    /**
     * Reads a list of strings, empty when the call carried none; each element is read as text.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return The values, never {@code null}.
     */
    public static List<String> strings(final Map<String, Object> fields, final String name) {
        if (!(fields.get(name) instanceof List<?> values)) {
            return List.of();
        }
        return values.stream().map(String::valueOf).toList();
    }

    /**
     * Reads an optional list of strings, {@code null} when it is absent or not a list; each element
     * is read as text, as {@link #strings} reads it.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return The values, or {@code null}.
     */
    public static @Nullable List<String> optionalStrings(
            final Map<String, Object> fields, final String name) {
        return fields.get(name) instanceof List<?> ? strings(fields, name) : null;
    }
}
