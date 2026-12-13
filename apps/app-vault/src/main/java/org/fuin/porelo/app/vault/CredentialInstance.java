package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.jspecify.annotations.Nullable;

/**
 * An adapter's instance as a call names it, the contract's {@code CredentialInstance}.
 *
 * @param adapter The adapter.
 * @param address Its address.
 * @param path A path below it as sent, "" included; {@code null} when no string was sent.
 */
public record CredentialInstance(String adapter, String address, @Nullable String path) {

    /**
     * Reads an instance a call carries and checks it as a credential's instance.
     *
     * @param value What the call carried under {@code instance}.
     * @return The instance.
     * @throws BadRequest Naming {@code instance}, or its adapter or address that is no string.
     * @throws CredentialException For an instance no credential can name.
     */
    public static CredentialInstance read(final @Nullable Object value) {
        if (!(value instanceof Map<?, ?> instance)) {
            throw new BadRequest("instance");
        }
        final CredentialInstance read =
                new CredentialInstance(
                        CredentialHolder.given(instance.get("adapter"), "instance.adapter"),
                        CredentialHolder.given(instance.get("address"), "instance.address"),
                        instance.get("path") instanceof String path ? path : null);
        read.credential();
        return read;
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
