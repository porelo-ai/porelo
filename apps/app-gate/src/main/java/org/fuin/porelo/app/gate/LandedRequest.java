package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Landed} asks.
 *
 * @param project The project's name; "" when the call named none.
 * @param upstream The upstream, or {@code null} when the call sent no string.
 * @param repository The repository, or {@code null} when the call sent no string.
 * @param name The pending push; "" when the call sent no string.
 * @param branch The upstream branch it was merged onto; "" when the call sent no string.
 */
public record LandedRequest(
        String project,
        @Nullable String upstream,
        @Nullable String repository,
        String name,
        String branch)
        implements GateNaming {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static LandedRequest from(final Map<String, Object> fields) {
        return new LandedRequest(
                RequestFields.text(fields, "project"),
                RequestFields.optionalText(fields, "upstream"),
                RequestFields.optionalText(fields, "repository"),
                RequestFields.text(fields, "name"),
                RequestFields.text(fields, "branch"));
    }
}
