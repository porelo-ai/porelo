package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code HostIdentityKeep} asks.
 *
 * <p>The identity is held to the contract's types as the call is read, a fault in it naming {@code
 * identity}; {@link HostIdentity#checked} then checks what it says whole, after the caller, the
 * host and the vault, so such a refusal names the field the check names.
 *
 * @param host The host, as its card names it.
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
     * @return The request.
     * @throws BadRequest Naming the first field that is missing or of another type; an identity is
     *     held to its types here, and to what it says when it is kept.
     */
    public static HostIdentityKeepRequest from(final Map<String, Object> fields) {
        return new HostIdentityKeepRequest(
                RequestFields.text(fields, "host"),
                RequestFields.object(fields, "identity", HostIdentityKeepRequest::offered),
                RequestFields.optionalFlag(fields, "replace"));
    }

    /** An identity of the contract's types, its value kept as sent for the check that keeps it. */
    private static Offered offered(final Map<String, Object> identity) {
        RequestFields.text(identity, "host");
        RequestFields.object(identity, "organization", HostIdentityKeepRequest::key);
        RequestFields.objects(
                identity,
                "repositories",
                repository -> {
                    RequestFields.text(repository, "project");
                    RequestFields.text(repository, "repository");
                    RequestFields.text(repository, "address");
                    RequestFields.number(repository, "key_id");
                    RequestFields.text(repository, "title");
                    return key(repository);
                });
        RequestFields.objects(
                identity,
                "ssh_host_keys",
                hostKey -> {
                    RequestFields.text(hostKey, "type");
                    return key(hostKey);
                });
        return new Offered(identity);
    }

    /** A key's halves, each of its type. */
    private static Boolean key(final Map<String, Object> key) {
        RequestFields.text(key, "public");
        RequestFields.optionalText(key, "private");
        return Boolean.TRUE;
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
