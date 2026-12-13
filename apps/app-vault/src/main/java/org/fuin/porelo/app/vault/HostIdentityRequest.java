package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code HostIdentityRead} or {@code HostIdentityPublic} asks.
 *
 * @param host The host, as its card names it; "" when the call named none.
 */
public record HostIdentityRequest(String host) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static HostIdentityRequest from(final Map<String, Object> fields) {
        return new HostIdentityRequest(RequestFields.text(fields, "host"));
    }
}
