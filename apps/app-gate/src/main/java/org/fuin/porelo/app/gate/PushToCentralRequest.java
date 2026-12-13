package org.fuin.porelo.app.gate;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code PushToCentral} asks.
 *
 * <p>A selection that is no list of strings is never refused as a malformed call: the push refuses
 * it as a selection of its own, once it runs, so {@link #malformed} names it apart.
 *
 * @param project The project's name; "" when the call sent no string.
 * @param repositories The repositories selected, or {@code null} when the call sent none or sent no
 *     list of strings.
 */
public record PushToCentralRequest(String project, @Nullable List<String> repositories) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static PushToCentralRequest from(final Map<String, Object> fields) {
        return new PushToCentralRequest(
                RequestFields.text(fields, "project"),
                fields.get("repositories") instanceof List<?> names
                                && names.stream().allMatch(String.class::isInstance)
                        ? names.stream().map(String.class::cast).toList()
                        : null);
    }

    /**
     * Names the selection when the call sent it as no list of strings.
     *
     * @param fields What the call carried.
     * @return {@code repositories}, or {@code null} when the selection is absent or can be read.
     */
    public static @Nullable BadRequest malformed(final Map<String, Object> fields) {
        final Object value = fields.get("repositories");
        if (value == null || from(fields).repositories() != null) {
            return null;
        }
        return new BadRequest("repositories");
    }

    /**
     * Returns the repositories the push selects.
     *
     * @return Them, empty for every repository of the person's configuration.
     */
    public List<String> selected() {
        return repositories == null ? List.of() : repositories;
    }
}
