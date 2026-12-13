package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code TrustHostKey} asks.
 *
 * @param host The host on its port, as {@link HostKeysRequest} reads it.
 * @param fingerprint The fingerprint the person confirmed; "" when the call named none.
 */
public record TrustHostKeyRequest(String host, String fingerprint) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws org.fuin.porelo.app.base.BadRequest For a host that is none, or one ssh-keyscan would
     *     read as an option.
     */
    public static TrustHostKeyRequest from(final Map<String, Object> fields) {
        return new TrustHostKeyRequest(
                HostKeysRequest.hostName(fields), RequestFields.text(fields, "fingerprint"));
    }
}
