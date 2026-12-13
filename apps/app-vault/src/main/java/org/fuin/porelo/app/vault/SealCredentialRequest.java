package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code SealCredential} asks: a vault entry by name, or an agent's sign-in.
 *
 * @param key The receiving key the host made, which is public.
 * @param name The vault entry, or {@code null} when no string was sent.
 * @param agent The agent as sent, blank included, or {@code null} when no string was sent.
 * @param provider The provider as sent, blank included, or {@code null} when no string was sent.
 * @param configDirectory Where the agent keeps its sign-in, or {@code null}: absent, blank or no
 *     string.
 */
public record SealCredentialRequest(
        String key,
        @Nullable String name,
        @Nullable String agent,
        @Nullable String provider,
        @Nullable String configDirectory) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static SealCredentialRequest from(final Map<String, Object> fields) {
        return new SealCredentialRequest(
                RequestFields.text(fields, "key"),
                RequestFields.optionalText(fields, "name"),
                RequestFields.optionalText(fields, "agent"),
                RequestFields.optionalText(fields, "provider"),
                RequestFields.absent(fields, "configDirectory"));
    }

    /**
     * The vault entry's name.
     *
     * @return It, "" when the call named none.
     */
    public String entry() {
        return name == null ? "" : name;
    }

    /**
     * Whether the call asks for an agent's sign-in: an agent or provider sent as a string, blank
     * included, as ImportCredential takes it.
     *
     * @return Whether it does.
     */
    public boolean signIn() {
        return agent != null || provider != null;
    }

    /**
     * The agent named.
     *
     * @return It, or {@code null} for a blank one or none: the only one installed.
     */
    public @Nullable String agentNamed() {
        return agent == null || agent.isBlank() ? null : agent;
    }
}
