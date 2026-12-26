package org.fuin.porelo.containers;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.contracts.base.JsonException;
import org.fuin.porelo.contracts.base.StrictJson;
import org.jspecify.annotations.Nullable;

/**
 * One object of a JSON document, read member by member by exact name and type. {@link #end} refuses
 * whatever has a value and was not read, so nothing is passed over unseen. A member with its type's
 * empty value counts as not given.
 */
final class StrictObject {

    private final String prefix;

    private final Map<String, @Nullable Object> members = new LinkedHashMap<>();

    private final Set<String> read = new HashSet<>();

    private StrictObject(final String prefix, final Map<?, ?> given) {
        this.prefix = prefix;
        given.forEach((name, value) -> members.put(String.valueOf(name), value));
    }

    /**
     * Reads a document whose root is an object, each member there once.
     *
     * @param body Its bytes.
     * @return The object.
     * @throws Refused When it is none.
     */
    static StrictObject parse(final byte[] body) {
        try {
            if (StrictJson.parse(body) instanceof Map<?, ?> root) {
                return new StrictObject("", root);
            }
        } catch (JsonException ex) {
            throw new Refused(400, "the body is no JSON with each member once");
        }
        throw new Refused(400, "the body is no JSON object");
    }

    /** Tells whether a value says nothing: null, false, 0, "", [], or an object of such values. */
    static boolean empty(final @Nullable Object value) {
        return switch (value) {
            case null -> true;
            case Boolean flag -> !flag;
            case Number number -> number.doubleValue() == 0;
            case String text -> text.isEmpty();
            case List<?> list -> list.isEmpty();
            case Map<?, ?> map -> map.values().stream().allMatch(StrictObject::empty);
            default -> false;
        };
    }

    /** The names of this object's members, as a map with names of its own has them. */
    Set<String> names() {
        return members.keySet();
    }

    boolean given(final String name) {
        return !empty(members.get(name));
    }

    private @Nullable Object take(final String name) {
        read.add(name);
        final Object value = members.get(name);
        return empty(value) ? null : value;
    }

    @Nullable String text(final String name) {
        final Object value = take(name);
        if (value == null) {
            return null;
        }
        return checked(value, name);
    }

    String required(final String name) {
        final String value = text(name);
        if (value == null) {
            throw new Refused(400, prefix + name + " is missing");
        }
        return value;
    }

    boolean flag(final String name) {
        final Object value = take(name);
        if (value != null && !(value instanceof Boolean)) {
            throw new Refused(400, prefix + name + " is neither true nor false");
        }
        return value != null;
    }

    long number(final String name) {
        final Object value = take(name);
        if (value == null) {
            return 0;
        }
        if (value instanceof Long || value instanceof Integer) {
            return ((Number) value).longValue();
        }
        throw new Refused(400, prefix + name + " is no whole number");
    }

    /** A list of texts, or one text alone, which Docker reads as a list of one. */
    @Nullable List<String> texts(final String name) {
        final Object value = take(name);
        if (value == null) {
            return null;
        }
        if (value instanceof String) {
            return List.of(checked(value, name));
        }
        if (!(value instanceof List<?> list)) {
            throw new Refused(400, prefix + name + " is no list of texts");
        }
        final List<String> texts = new ArrayList<>();
        for (final Object each : list) {
            texts.add(checked(each, name));
        }
        return List.copyOf(texts);
    }

    /** An object of texts under names of the build's own. */
    Map<String, String> textMap(final String name) {
        final StrictObject object = object(name);
        final Map<String, String> texts = new LinkedHashMap<>();
        for (final String each : object.names()) {
            final Object value = object.members.get(each);
            texts.put(checked(each, name), value == null ? "" : checked(value, name));
        }
        return texts;
    }

    StrictObject object(final String name) {
        final Object value = take(name);
        if (value == null) {
            // An object whose values are all empty still names them, as an exposed port does.
            return new StrictObject(
                    prefix + name + ".",
                    members.get(name) instanceof Map<?, ?> empty ? empty : Map.of());
        }
        if (value instanceof Map<?, ?> object) {
            return new StrictObject(prefix + name + ".", object);
        }
        throw new Refused(400, prefix + name + " is no object");
    }

    /** A list of texts, also in Docker's older form of an object that has each one true. */
    List<String> choices(final String name) {
        if (!(members.get(name) instanceof Map<?, ?>)) {
            final List<String> texts = texts(name);
            return texts == null ? List.of() : texts;
        }
        final StrictObject object = object(name);
        final List<String> chosen = new ArrayList<>();
        for (final String each : object.names()) {
            if (object.flag(each)) {
                chosen.add(each);
            }
        }
        return List.copyOf(chosen);
    }

    /** Checks a list of whole numbers. */
    void numbers(final String name) {
        if (!(take(name) instanceof List<?> list)
                || !list.stream().allMatch(each -> each instanceof Number)) {
            throw new Refused(400, prefix + name + " is no list of numbers");
        }
    }

    /** A list of objects. */
    List<StrictObject> objects(final String name) {
        final Object value = take(name);
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            throw new Refused(400, prefix + name + " is no list");
        }
        final List<StrictObject> objects = new ArrayList<>();
        for (final Object each : list) {
            if (!(each instanceof Map<?, ?> object)) {
                throw new Refused(400, prefix + name + " is no list of objects");
            }
            objects.add(new StrictObject(prefix + name + ".", object));
        }
        return objects;
    }

    /**
     * Refuses what has a value and was not read.
     *
     * @param why What is said of a name that is known and refused; any other is unknown.
     */
    void end(final Map<String, String> why) {
        for (final Map.Entry<String, @Nullable Object> each : members.entrySet()) {
            if (!read.contains(each.getKey()) && !empty(each.getValue())) {
                throw new Refused(
                        403,
                        prefix
                                + shown(each.getKey())
                                + " is refused: "
                                + why.getOrDefault(
                                        each.getKey(), "a task's containers do not know it"));
            }
        }
    }

    /**
     * Refuses every member with a value but some, for an object whose names are the build's own.
     *
     * @param known The names that were read.
     * @param why What is said of any other.
     */
    void endBut(final Set<String> known, final String why) {
        for (final Map.Entry<String, @Nullable Object> each : members.entrySet()) {
            if (!known.contains(each.getKey()) && !empty(each.getValue())) {
                throw new Refused(403, prefix + shown(each.getKey()) + " is refused: " + why);
            }
        }
    }

    /** A name the build chose, cut and without control characters, for a message. */
    static String shown(final String name) {
        final String plain = name.replaceAll("\\p{Cntrl}", "?");
        return plain.length() > 200 ? plain.substring(0, 200) + "..." : plain;
    }

    private String checked(final @Nullable Object value, final String name) {
        if (!(value instanceof String text)) {
            throw new Refused(400, prefix + name + " holds something that is no text");
        }
        if (text.indexOf('\0') >= 0) {
            throw new Refused(400, prefix + name + " holds a NUL character");
        }
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(text)) {
            throw new Refused(400, prefix + name + " holds half a character");
        }
        return text;
    }
}
