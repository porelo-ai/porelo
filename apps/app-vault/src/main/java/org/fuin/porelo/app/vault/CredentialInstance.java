package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.jspecify.annotations.Nullable;

/**
 * An adapter's instance as a call names it, the contract's {@code CredentialInstance}.
 *
 * @param adapter The adapter.
 * @param address Its address.
 * @param path A path below it as sent, "" included; {@code null} when none was sent.
 */
public record CredentialInstance(String adapter, String address, @Nullable String path) {

    /**
     * Reads an instance a call carries; {@link #credential()} checks it as a credential's instance
     * once the whole call is read.
     *
     * @param instance The instance's own fields, as the call carried them.
     * @return The instance.
     * @throws BadRequest Naming a field of the instance that is missing or of another type.
     */
    public static CredentialInstance read(final Map<String, Object> instance) {
        return new CredentialInstance(
                RequestFields.text(instance, "adapter"),
                RequestFields.text(instance, "address"),
                RequestFields.optionalText(instance, "path"));
    }

    /**
     * Returns the instance a credential names.
     *
     * @return It; an empty path names none.
     * @throws CredentialException For an instance no credential can name.
     */
    public Credential.Instance credential() {
        return new Credential.Instance(
                adapter, address, path == null || path.isEmpty() ? null : path);
    }
}
