package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code KeepHostVaultShare} asks.
 *
 * @param vault The vault's path as the caller resolved it; "" when the call named none.
 * @param share The share that opens it, base64; a secret.
 */
public record KeepHostVaultShareRequest(String vault, String share) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static KeepHostVaultShareRequest from(final Map<String, Object> fields) {
        return new KeepHostVaultShareRequest(
                RequestFields.text(fields, "vault"), RequestFields.text(fields, "share"));
    }

    /**
     * Names the request without its share.
     *
     * @return The vault and that a share is carried.
     */
    @Override
    public String toString() {
        return "KeepHostVaultShareRequest[vault=" + vault + ", share=(the host vault's share)]";
    }
}
