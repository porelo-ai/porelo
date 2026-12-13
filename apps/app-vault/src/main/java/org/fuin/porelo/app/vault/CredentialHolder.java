package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.jspecify.annotations.Nullable;

/**
 * Whose credential a call names, the contract's {@code CredentialHolder}.
 *
 * @param kind The holder's kind as sent.
 * @param identity Its identity as sent, "" included; {@code null} when no string was sent.
 */
public record CredentialHolder(String kind, @Nullable String identity) {

    /**
     * Reads a holder a call carries and checks it as a credential's holder.
     *
     * @param value What the call carried under {@code holder}.
     * @return The holder.
     * @throws BadRequest Naming {@code holder}, or its kind that is no string.
     * @throws CredentialException For a holder no credential can have.
     */
    public static CredentialHolder read(final @Nullable Object value) {
        if (!(value instanceof Map<?, ?> holder)) {
            throw new BadRequest("holder");
        }
        final CredentialHolder read =
                new CredentialHolder(
                        given(holder.get("kind"), "holder.kind"),
                        holder.get("identity") instanceof String identity ? identity : null);
        read.credential();
        return read;
    }

    /**
     * Returns the holder a credential names.
     *
     * @return It; an empty identity names none.
     * @throws CredentialException For a holder no credential can have.
     */
    public Credential.Holder credential() {
        return new Credential.Holder(
                kind, identity == null || identity.isEmpty() ? null : identity);
    }

    /**
     * Reads a string the caller must give.
     *
     * @param value What the call carried there.
     * @param field Where, for the refusal.
     * @return It.
     * @throws BadRequest Naming the field, for a value that is missing or no string.
     */
    static String given(final @Nullable Object value, final String field) {
        if (value instanceof String text) {
            return text;
        }
        throw new BadRequest(field);
    }
}
