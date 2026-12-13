package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.jspecify.annotations.Nullable;

/**
 * Whose credential a call names, the contract's {@code CredentialHolder}.
 *
 * @param kind The holder's kind as sent.
 * @param identity Its identity as sent, "" included; {@code null} when none was sent.
 */
public record CredentialHolder(String kind, @Nullable String identity) {

    /**
     * Reads a holder a call carries; {@link #credential()} checks it as a credential's holder once
     * the whole call is read.
     *
     * @param holder The holder's own fields, as the call carried them.
     * @return The holder.
     * @throws BadRequest Naming a field of the holder that is missing or of another type.
     */
    public static CredentialHolder read(final Map<String, Object> holder) {
        return new CredentialHolder(
                RequestFields.text(holder, "kind"), RequestFields.optionalText(holder, "identity"));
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
}
