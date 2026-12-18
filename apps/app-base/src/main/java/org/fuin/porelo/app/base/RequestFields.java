package org.fuin.porelo.app.base;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import org.fuin.porelo.wire.varlink.VarlinkNumbers;
import org.jspecify.annotations.Nullable;

/**
 * Reads the fields of a request as a caller sent them: the one place a request record's reading
 * turns a sent value into a field.
 *
 * <p>Each reader is strict, as the contract types the field: a required field that is absent or
 * {@code null}, and any field sent as a value of another type, is refused with {@link BadRequest}
 * naming it, so a malformed call never reads as a default and acts. An optional field that is
 * absent or {@code null} reads as {@code null}. A field of a type with fields of its own is read by
 * the record's reader for that type, and a fault inside it names the outer field.
 */
public final class RequestFields {

    private RequestFields() {}

    /**
     * Reads a required text field.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value.
     * @throws BadRequest For a value that is absent, {@code null} or not a string.
     */
    public static String text(final Map<String, Object> fields, final String name) {
        if (!(fields.get(name) instanceof String string)) {
            throw new BadRequest(name);
        }
        return string;
    }

    /**
     * Reads an optional text field.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value, or {@code null} when it was not sent or sent as {@code null}.
     * @throws BadRequest For a value that is not a string.
     */
    public static @Nullable String optionalText(
            final Map<String, Object> fields, final String name) {
        return fields.get(name) == null ? null : text(fields, name);
    }

    /**
     * Reads an optional text field where a blank one means the same as none.
     *
     * <p>Distinct from {@link #empty}: here a blank name is no name, while there only "" is.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value, or {@code null} when it was not sent or is blank.
     * @throws BadRequest For a value that is not a string.
     */
    public static @Nullable String absent(final Map<String, Object> fields, final String name) {
        final String value = optionalText(fields, name);
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * Reads an optional text field where "" means the same as none.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value, or {@code null} when it was not sent or is empty.
     * @throws BadRequest For a value that is not a string.
     */
    public static @Nullable String empty(final Map<String, Object> fields, final String name) {
        final String value = optionalText(fields, name);
        return value == null || value.isEmpty() ? null : value;
    }

    /**
     * Reads a required text field that becomes an argument of another program - a URL, an upstream,
     * a host - refusing one that would be read there as an option.
     *
     * <p>git and ssh-keyscan take these as positional arguments, and a value starting with a dash
     * is an option to them: {@code --upload-pack=...} is a command git runs.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value.
     * @throws BadRequest For a value that is absent, no string or starts with a dash.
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
     * Reads a required flag.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value.
     * @throws BadRequest For a value that is absent, {@code null} or not a boolean.
     */
    public static boolean flag(final Map<String, Object> fields, final String name) {
        if (!(fields.get(name) instanceof Boolean value)) {
            throw new BadRequest(name);
        }
        return value;
    }

    /**
     * Reads an optional flag.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value, or {@code null} when it was not sent or sent as {@code null}.
     * @throws BadRequest For a value that is not a boolean.
     */
    public static @Nullable Boolean optionalFlag(
            final Map<String, Object> fields, final String name) {
        return fields.get(name) == null ? null : flag(fields, name);
    }

    /**
     * Reads a whole number that must be sent, never cutting one to it.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value.
     * @throws BadRequest For a value that is absent or no whole number; a fraction and a float form
     *     such as {@code 1.0} are no whole number.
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
     * Reads a whole number within an int that must be sent, never cutting one to it.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return Its value.
     * @throws BadRequest For a value that is absent or no whole number within an int.
     */
    public static int wholeInt(final Map<String, Object> fields, final String name) {
        return VarlinkNumbers.wholeInt(fields.get(name)).orElseThrow(() -> new BadRequest(name));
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
        return fields.get(name) == null ? null : wholeInt(fields, name);
    }

    /** A required text field that must name one of {@code values}. */
    private static String oneOf(
            final Map<String, Object> fields, final String name, final Set<String> values) {
        final String value = text(fields, name);
        if (!values.contains(value)) {
            throw new BadRequest(name);
        }
        return value;
    }

    /**
     * Reads an optional text field that must name one of the contract's values of an enum.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @param values The values the contract names.
     * @return The value sent, or {@code null} when it was not sent.
     * @throws BadRequest For a value that is no string or not one of {@code values}.
     */
    public static @Nullable String optionalOneOf(
            final Map<String, Object> fields, final String name, final Set<String> values) {
        return fields.get(name) == null ? null : oneOf(fields, name, values);
    }

    /**
     * Refuses a call that carries a field its method no longer takes, sent as {@code null} or as
     * any value: a caller that still sends it expects what it once meant.
     *
     * @param fields What the call carried.
     * @param name Field the method no longer takes.
     * @throws BadRequest Naming it, when it was sent.
     */
    public static void gone(final Map<String, Object> fields, final String name) {
        if (fields.containsKey(name)) {
            throw new BadRequest(name);
        }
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
     * Reads a required list of strings.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return The values.
     * @throws BadRequest For a value that is absent, no list or holds anything but strings.
     */
    public static List<String> strings(final Map<String, Object> fields, final String name) {
        if (!(fields.get(name) instanceof List<?> values)) {
            throw new BadRequest(name);
        }
        final List<String> read = new ArrayList<>(values.size());
        for (final Object value : values) {
            if (!(value instanceof String string)) {
                throw new BadRequest(name);
            }
            read.add(string);
        }
        return List.copyOf(read);
    }

    /**
     * Reads an optional list of strings, as {@link #strings} reads a required one.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return The values, or {@code null} when it was not sent.
     * @throws BadRequest For a value that is no list or holds anything but strings.
     */
    public static @Nullable List<String> optionalStrings(
            final Map<String, Object> fields, final String name) {
        return fields.get(name) == null ? null : strings(fields, name);
    }

    /**
     * Reads an optional map from names to texts, the contract's {@code [string]string}.
     *
     * @param fields What the call carried.
     * @param name Field to read.
     * @return The entries in the order sent, or {@code null} when it was not sent.
     * @throws BadRequest For a value that is no map or holds a value that is no string.
     */
    public static @Nullable Map<String, String> optionalTexts(
            final Map<String, Object> fields, final String name) {
        final Map<?, ?> read = optionalMap(fields, name);
        if (read == null) {
            return null;
        }
        final Map<String, String> texts = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> entry : read.entrySet()) {
            if (!(entry.getKey() instanceof String key)
                    || !(entry.getValue() instanceof String text)) {
                throw new BadRequest(name);
            }
            texts.put(key, text);
        }
        return texts;
    }

    /**
     * Reads a required field of a type with fields of its own, through that type's reader; any
     * fault the reader finds inside it names this field.
     *
     * @param <T> What the type reads as.
     * @param fields What the call carried.
     * @param name Field to read.
     * @param reader The type's reader, over the field's own fields.
     * @return What the reader made of it.
     * @throws BadRequest Naming this field, for a value that is absent, no object or one its reader
     *     refuses.
     */
    public static <T> T object(
            final Map<String, Object> fields,
            final String name,
            final Function<Map<String, Object>, T> reader) {
        final Map<String, Object> inner = optionalFields(fields, name);
        if (inner == null) {
            throw new BadRequest(name);
        }
        return inside(name, inner, reader);
    }

    /**
     * Reads an optional field of a type with fields of its own, as {@link #object} reads a required
     * one.
     *
     * @param <T> What the type reads as.
     * @param fields What the call carried.
     * @param name Field to read.
     * @param reader The type's reader, over the field's own fields.
     * @return What the reader made of it, or {@code null} when it was not sent.
     * @throws BadRequest Naming this field, for a value that is no object or one its reader
     *     refuses.
     */
    public static <T> @Nullable T optionalObject(
            final Map<String, Object> fields,
            final String name,
            final Function<Map<String, Object>, T> reader) {
        final Map<String, Object> inner = optionalFields(fields, name);
        return inner == null ? null : inside(name, inner, reader);
    }

    /**
     * Reads a required list whose elements are each of a type with fields of its own, through the
     * element type's reader; any fault inside one names this field.
     *
     * @param <T> What an element reads as.
     * @param fields What the call carried.
     * @param name Field to read.
     * @param reader The element type's reader, over an element's own fields.
     * @return The elements read, in order.
     * @throws BadRequest Naming this field, for a value that is absent, no list or holds an element
     *     its reader refuses.
     */
    public static <T> List<T> objects(
            final Map<String, Object> fields,
            final String name,
            final Function<Map<String, Object>, T> reader) {
        if (!(fields.get(name) instanceof List<?> values)) {
            throw new BadRequest(name);
        }
        final List<T> read = new ArrayList<>(values.size());
        for (final Object value : values) {
            if (!(value instanceof Map<?, ?> element)) {
                throw new BadRequest(name);
            }
            read.add(inside(name, keyed(element, name), reader));
        }
        return List.copyOf(read);
    }

    /**
     * Reads an optional list as {@link #objects} reads a required one.
     *
     * @param <T> What an element reads as.
     * @param fields What the call carried.
     * @param name Field to read.
     * @param reader The element type's reader, over an element's own fields.
     * @return The elements read, in order, or {@code null} when it was not sent.
     * @throws BadRequest Naming this field, for a value that is no list or holds an element its
     *     reader refuses.
     */
    public static <T> @Nullable List<T> optionalObjectList(
            final Map<String, Object> fields,
            final String name,
            final Function<Map<String, Object>, T> reader) {
        return fields.get(name) == null ? null : objects(fields, name, reader);
    }

    /**
     * Reads an optional map from names to values of a type with fields of its own, the contract's
     * {@code [string]Type}; any fault inside one names this field.
     *
     * @param <T> What a value reads as.
     * @param fields What the call carried.
     * @param name Field to read.
     * @param reader The value type's reader, over the value's own fields.
     * @return The entries in the order sent, or {@code null} when it was not sent.
     * @throws BadRequest Naming this field, for a value that is no map or holds a value its reader
     *     refuses.
     */
    public static <T> @Nullable Map<String, T> optionalObjects(
            final Map<String, Object> fields,
            final String name,
            final Function<Map<String, Object>, T> reader) {
        final Map<?, ?> read = optionalMap(fields, name);
        if (read == null) {
            return null;
        }
        final Map<String, T> values = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> entry : read.entrySet()) {
            if (!(entry.getKey() instanceof String key)
                    || !(entry.getValue() instanceof Map<?, ?> value)) {
                throw new BadRequest(name);
            }
            values.put(key, inside(name, keyed(value, name), reader));
        }
        return values;
    }

    /** The field's object, its keys checked and an entry sent as null left out, or null. */
    private static @Nullable Map<String, Object> optionalFields(
            final Map<String, Object> fields, final String name) {
        final Map<?, ?> map = optionalMap(fields, name);
        return map == null ? null : keyed(map, name);
    }

    /** The field's map as sent, or null when it was not sent. */
    private static @Nullable Map<?, ?> optionalMap(
            final Map<String, Object> fields, final String name) {
        final Object value = fields.get(name);
        if (value == null) {
            return null;
        }
        if (!(value instanceof Map<?, ?> map)) {
            throw new BadRequest(name);
        }
        return map;
    }

    private static Map<String, Object> keyed(final Map<?, ?> map, final String name) {
        final Map<String, Object> keyed = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new BadRequest(name);
            }
            if (entry.getValue() != null) {
                keyed.put(key, entry.getValue());
            }
        }
        return keyed;
    }

    private static <T> T inside(
            final String name,
            final Map<String, Object> inner,
            final Function<Map<String, Object>, T> reader) {
        try {
            return reader.apply(inner);
        } catch (final BadRequest bad) {
            throw new BadRequest(name);
        }
    }
}
