package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Moderate} asks.
 *
 * @param task Carried only because the contract lists it, and never read: a decision is the
 *     project's.
 * @param project The project whose peer is decided about; "" when the call sent no string.
 * @param name The peer; "" when the call sent no string.
 * @param held Whether to hold everything for it, or {@code null} to leave that as it is, as a value
 *     that is no boolean does.
 * @param mode A mode, refused when given, or {@code null} when the call sent none, an empty one or
 *     one that is no string.
 */
public record ModerateRequest(
        @Nullable String task,
        String project,
        String name,
        @Nullable Boolean held,
        @Nullable String mode) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static ModerateRequest from(final Map<String, Object> fields) {
        return new ModerateRequest(
                RequestFields.optionalText(fields, "task"),
                RequestFields.text(fields, "project"),
                RequestFields.text(fields, "name"),
                RequestFields.optionalFlag(fields, "held"),
                RequestFields.empty(fields, "mode"));
    }
}
