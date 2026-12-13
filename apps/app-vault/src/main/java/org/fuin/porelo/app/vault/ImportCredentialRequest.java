package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code ImportCredential} asks.
 *
 * @param agent The agent, or {@code null} for the only one installed: absent, blank or no string.
 * @param configDirectory Where the agent keeps its sign-in, or {@code null} for what it declares.
 * @param provider The provider as sent, blank included, or {@code null} when no string was sent: a
 *     blank one is no provider's name and is refused, where read as none it would import whatever
 *     the agent answers.
 */
public record ImportCredentialRequest(
        @Nullable String agent, @Nullable String configDirectory, @Nullable String provider) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static ImportCredentialRequest from(final Map<String, Object> fields) {
        return new ImportCredentialRequest(
                RequestFields.absent(fields, "agent"),
                RequestFields.absent(fields, "configDirectory"),
                RequestFields.optionalText(fields, "provider"));
    }
}
