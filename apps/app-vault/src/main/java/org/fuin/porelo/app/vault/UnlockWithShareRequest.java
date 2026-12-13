package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code UnlockWithShare} asks.
 *
 * @param vault The vault the caller means; {@code null} when the call named none.
 * @param share The device's share, base64; a secret.
 * @param minutes How long the vault stays open, or {@code null} for the default.
 */
public record UnlockWithShareRequest(
        @Nullable String vault, String share, @Nullable Integer minutes) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming the first field that is missing or of another type.
     */
    public static UnlockWithShareRequest from(final Map<String, Object> fields) {
        return new UnlockWithShareRequest(
                RequestFields.optionalText(fields, "vault"),
                RequestFields.text(fields, "share"),
                RequestFields.optionalInt(fields, "minutes"));
    }

    /**
     * Names the request without its share.
     *
     * @return The vault and minutes, and that a share is carried.
     */
    @Override
    public String toString() {
        return "UnlockWithShareRequest[vault="
                + vault
                + ", share=(the device's share), minutes="
                + minutes
                + "]";
    }
}
