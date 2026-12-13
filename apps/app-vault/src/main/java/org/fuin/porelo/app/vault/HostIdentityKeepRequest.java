package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code HostIdentityKeep} asks.
 *
 * <p>The identity is carried as the caller sent it: {@link HostIdentity#checked} checks it whole,
 * after the caller, the host and the vault, so a refusal names the field the check names.
 *
 * @param host The host, as its card names it; "" when the call named none.
 * @param identity The identity offered, private halves included.
 * @param replace Whether to replace a kept identity that the offered one does not only add to.
 */
public record HostIdentityKeepRequest(String host, Offered identity, @Nullable Boolean replace) {

    /**
     * An identity as a caller sent it, before it is checked; it holds private keys.
     *
     * @param value The value sent, {@code null} when the call carried none.
     */
    public record Offered(@Nullable Object value) {

        /**
         * Names the identity without what it holds.
         *
         * @return That an identity is carried.
         */
        @Override
        public String toString() {
            return "Offered[(a host's identity, private halves included)]";
        }
    }

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a replace that is not a boolean reads as {@code null}.
     */
    public static HostIdentityKeepRequest from(final Map<String, Object> fields) {
        return new HostIdentityKeepRequest(
                RequestFields.text(fields, "host"),
                new Offered(fields.get("identity")),
                RequestFields.optionalFlag(fields, "replace"));
    }

    /**
     * Whether the call replaces whatever is kept.
     *
     * @return True only for a replace sent as {@code true}.
     */
    public boolean replacing() {
        return Boolean.TRUE.equals(replace);
    }

    /**
     * Names the request without the identity's keys.
     *
     * @return The host, that an identity is carried, and replace.
     */
    @Override
    public String toString() {
        return "HostIdentityKeepRequest[host="
                + host
                + ", identity="
                + identity
                + ", replace="
                + replace
                + "]";
    }
}
