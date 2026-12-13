package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code PendingBundle} asks.
 *
 * @param project The project's name.
 * @param upstream The upstream, or {@code null} when the call sent none.
 * @param repository The repository, or {@code null} when the call sent none.
 * @param name The pending push.
 * @param branch Read and not used: the bundle leaves out what any branch in the mirror holds.
 */
public record PendingBundleRequest(
        String project,
        @Nullable String upstream,
        @Nullable String repository,
        String name,
        @Nullable String branch)
        implements GateNaming {

    /**
     * Reads a call, refusing a field that is missing or of another type.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static PendingBundleRequest from(final Map<String, Object> fields) {
        return new PendingBundleRequest(
                RequestFields.text(fields, "project"),
                RequestFields.optionalText(fields, "upstream"),
                RequestFields.optionalText(fields, "repository"),
                RequestFields.text(fields, "name"),
                RequestFields.optionalText(fields, "branch"));
    }
}
