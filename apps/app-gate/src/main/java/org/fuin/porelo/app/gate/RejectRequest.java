package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Reject} asks.
 *
 * @param project The project's name.
 * @param upstream The upstream, or {@code null} when the call sent none.
 * @param repository The repository, or {@code null} when the call sent none.
 * @param name The pending push.
 * @param reviewed The commit the person reviewed, as the call names it.
 * @param reason The person's words, or {@code null} when the call sent none, empty ones or no
 *     string.
 * @param force Whether to discard work the upstream holds, or {@code null} when the call sent no
 *     boolean.
 */
public record RejectRequest(
        String project,
        @Nullable String upstream,
        @Nullable String repository,
        String name,
        String reviewed,
        @Nullable String reason,
        @Nullable Boolean force)
        implements GateNaming {

    /**
     * Reads a call, refusing a field that is missing or of another type.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static RejectRequest from(final Map<String, Object> fields) {
        return new RejectRequest(
                RequestFields.text(fields, "project"),
                RequestFields.optionalText(fields, "upstream"),
                RequestFields.optionalText(fields, "repository"),
                RequestFields.text(fields, "name"),
                RequestFields.text(fields, "reviewed"),
                RequestFields.empty(fields, "reason"),
                RequestFields.optionalFlag(fields, "force"));
    }

    /**
     * Returns whether work the upstream holds is discarded all the same.
     *
     * @return True only when the call said so.
     */
    public boolean forced() {
        return Boolean.TRUE.equals(force);
    }
}
