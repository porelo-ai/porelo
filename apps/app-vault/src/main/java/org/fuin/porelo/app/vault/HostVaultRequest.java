package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code HostVaultShare}, {@code ReadHostVaultShare} or {@code ForgetHostVaultShare}
 * asks: which vault the caller means.
 *
 * @param vault The vault's path as the caller resolved it; "" when the call named none.
 */
public record HostVaultRequest(String vault) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static HostVaultRequest from(final Map<String, Object> fields) {
        return new HostVaultRequest(RequestFields.text(fields, "vault"));
    }
}
