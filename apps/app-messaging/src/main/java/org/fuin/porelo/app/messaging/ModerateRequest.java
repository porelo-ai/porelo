package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Moderate} asks.
 *
 * @param task The task whose conversation the decision is for, or {@code null} for the tasks that
 *     take part in none.
 * @param project The project whose peer is decided about.
 * @param name The peer.
 * @param held Whether to hold everything for it, or {@code null} to leave that as it is.
 * @param mode A mode, refused when given, or {@code null} when the call sent none or an empty one.
 */
public record ModerateRequest(
        @Nullable String task,
        String project,
        String name,
        @Nullable Boolean held,
        @Nullable String mode) {

    /**
     * Reads a call, refusing a field that is missing or of another type.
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
