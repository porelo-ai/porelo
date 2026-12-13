package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code WriteDestination} asks.
 *
 * @param name The destination.
 * @param label What a person sees, or {@code null} for the name: absent, empty or no string.
 * @param upstream Where it leads.
 * @param authHeader The header the credential goes into, or {@code null} for {@code Authorization}:
 *     absent, empty or no string.
 * @param authPrefix What precedes the credential, or {@code null} for none.
 * @param authQuery The query parameter the credential goes into, or {@code null} for none.
 * @param dryRun Whether only to say what would be written.
 */
public record WriteDestinationRequest(
        String name,
        @Nullable String label,
        String upstream,
        @Nullable String authHeader,
        @Nullable String authPrefix,
        @Nullable String authQuery,
        @Nullable Boolean dryRun) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a dryRun that is not a boolean reads as {@code null}.
     * @throws org.fuin.porelo.app.base.BadRequest For an upstream that starts with a dash.
     */
    public static WriteDestinationRequest from(final Map<String, Object> fields) {
        return new WriteDestinationRequest(
                RequestFields.text(fields, "name"),
                RequestFields.empty(fields, "label"),
                RequestFields.address(fields, "upstream"),
                RequestFields.empty(fields, "authHeader"),
                RequestFields.empty(fields, "authPrefix"),
                RequestFields.empty(fields, "authQuery"),
                RequestFields.optionalFlag(fields, "dryRun"));
    }

    /**
     * Whether the call only asks what would be written.
     *
     * @return True only for a dryRun sent as {@code true}.
     */
    public boolean dry() {
        return Boolean.TRUE.equals(dryRun);
    }
}
