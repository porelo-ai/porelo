package org.fuin.porelo.containers;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The variables a container was made with, as an inspect answers them. They are kept in memory
 * alone, since a value may be a secret.
 *
 * @param values The values by name, the build's first.
 */
record Environment(Map<String, String> values) {

    /** Constructor that keeps its own copy, in the same order. */
    Environment {
        values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    /**
     * Joins what the build and the image set.
     *
     * @param build The build's variables, by name.
     * @param image The image's variables, by name; one the build sets too has the build's value.
     * @return Both.
     */
    static Environment of(final Map<String, String> build, final Map<String, String> image) {
        final Map<String, String> values = new LinkedHashMap<>(build);
        image.forEach(values::putIfAbsent);
        return new Environment(values);
    }

    /** Each as {@code NAME=value}, the form Docker answers. */
    List<String> entries() {
        return values.entrySet().stream()
                .map(each -> each.getKey() + "=" + each.getValue())
                .toList();
    }

    /** Without a value, which may be a secret. */
    @Override
    public String toString() {
        return "Environment" + values.keySet();
    }
}
