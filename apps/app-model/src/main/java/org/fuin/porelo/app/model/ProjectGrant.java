package org.fuin.porelo.app.model;

import java.util.Map;

/**
 * One thing a repository may reach, and which block granted it.
 *
 * <p>One list with a source on each entry rather than two lists to subtract from one another: a
 * repository's grants are <em>added</em> to the project's, and a screen showing both halves should
 * not have to work out which is which.
 *
 * @param value The set name or the host.
 * @param kind {@code set} or {@code domain}.
 * @param from {@code project} or {@code repository}.
 */
public record ProjectGrant(String value, String kind, String from) {

    /**
     * Returns this as plain values.
     *
     * @return The grant.
     */
    public Map<String, Object> asMap() {
        return Map.of("value", value, "kind", kind, "from", from);
    }
}
