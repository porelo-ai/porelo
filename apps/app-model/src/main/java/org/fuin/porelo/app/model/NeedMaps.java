package org.fuin.porelo.app.model;

import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.jspecify.annotations.Nullable;

/**
 * A credential's need as the contract's {@code Need} carries it, and back: the instance, the
 * service and function, the holder and, where one is stated, the account and the kind.
 */
public final class NeedMaps {

    private NeedMaps() {}

    /**
     * Returns the need's members, with the instance (never an address) as the contract states it.
     *
     * @param need What is needed.
     * @return The members; none holds a secret.
     */
    public static Map<String, Object> asMap(final CredentialNeed need) {
        final Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("instance", need.instance().asMap());
        fields.put("service", need.service());
        if (need.function() != null) {
            fields.put("function", need.function());
        }
        fields.put("holder", need.holder().asMap());
        if (need.account() != null) {
            fields.put("account", need.account());
        }
        if (need.kind() != null) {
            fields.put("kind", need.kind());
        }
        return fields;
    }

    /**
     * Reads a need written by {@link #asMap}.
     *
     * @param value What was written.
     * @return The need, or {@code null} when it is none or does not read.
     */
    public static @Nullable CredentialNeed read(final @Nullable Object value) {
        if (!(value instanceof Map<?, ?> fields)
                || !(fields.get("instance") instanceof Map<?, ?> instance)
                || !(instance.get("adapter") instanceof String adapter)
                || !(instance.get("address") instanceof String address)
                || !(fields.get("service") instanceof String service)
                || !(fields.get("holder") instanceof Map<?, ?> holder)
                || !(holder.get("kind") instanceof String kind)) {
            return null;
        }
        try {
            return new CredentialNeed(
                    new Credential.Instance(
                            adapter,
                            address,
                            instance.get("path") instanceof String path ? path : null),
                    service,
                    fields.get("function") instanceof String function ? function : null,
                    new Credential.Holder(
                            kind, holder.get("identity") instanceof String id ? id : null),
                    fields.get("account") instanceof String account ? account : null,
                    fields.get("kind") instanceof String wanted ? wanted : null);
        } catch (CredentialException ex) {
            return null;
        }
    }
}
