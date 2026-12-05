package org.fuin.porelo.ecosystem.api;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A credential a build tool's settings hold that cannot be offered, and why, so that the person
 * sees what was left out. Never the secret.
 *
 * @param id The tool's own name for it, such as a Maven server id.
 * @param reason Why it is not offered, in the adapter's words, never what the settings hold.
 * @param file The settings file that holds it, as for {@link Offer#file}.
 * @param line Its line, as for {@link Offer#line}.
 * @param origin Whose settings.
 */
public record NotOffered(String id, String reason, String file, int line, Offer.Origin origin) {

    /**
     * Constructor.
     *
     * @throws IllegalArgumentException Without an id or a reason, or with a place that may not
     *     stand so.
     */
    public NotOffered {
        if (id.isBlank()) {
            throw new IllegalArgumentException("a credential not offered needs an id");
        }
        if (reason.isBlank()) {
            throw new IllegalArgumentException("'" + id + "' is not offered without a reason");
        }
        Wire.checkPlace("'" + id + "'", file, line, origin == Offer.Origin.MACHINE);
    }

    Map<String, Object> asMap() {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", id);
        map.put("reason", reason);
        map.put("file", file);
        map.put("line", Integer.valueOf(line));
        map.put("origin", origin.name());
        return map;
    }

    static NotOffered of(final Map<?, ?> map) {
        return new NotOffered(
                Wire.required(map, "id"),
                Wire.required(map, "reason"),
                Wire.text(map, "file"),
                Wire.integer(map, "line"),
                Offer.Origin.valueOf(Wire.required(map, "origin")));
    }
}
