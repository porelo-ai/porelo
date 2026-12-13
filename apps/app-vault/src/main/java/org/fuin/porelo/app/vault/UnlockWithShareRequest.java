package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code UnlockWithShare} asks.
 *
 * @param vault The vault the caller means; {@code null} when the call named none, "" for one named
 *     by anything but a string.
 * @param share The device's share, base64; a secret.
 * @param minutes How long the vault stays open, or {@code null} for the default.
 */
public record UnlockWithShareRequest(
        @Nullable String vault, String share, @Nullable Integer minutes) {

    /**
     * Reads a call, never refusing it: minutes that are no whole number within an int read as
     * {@code null}, and {@link #malformed} names them, since a vault that is not the daemon's is
     * refused first.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static UnlockWithShareRequest from(final Map<String, Object> fields) {
        return new UnlockWithShareRequest(
                RequestFields.textIfSent(fields, "vault"),
                RequestFields.text(fields, "share"),
                malformed(fields) == null ? RequestFields.intOrNothing(fields, "minutes") : null);
    }

    /**
     * Names the call's malformed field, judged after the vault it names.
     *
     * @param fields What the call carried.
     * @return {@code minutes} when they were sent and are no whole number within an int, or {@code
     *     null}.
     */
    public static @Nullable BadRequest malformed(final Map<String, Object> fields) {
        try {
            RequestFields.intOrNothing(fields, "minutes");
            return null;
        } catch (BadRequest ex) {
            return ex;
        }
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
