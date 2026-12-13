package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code ReceiveCredential} asks.
 *
 * @param sealed The entry sealed to one of this daemon's receiving keys; its value, sealed.
 * @param name The name it was sealed under.
 * @param kind The kind it was sealed under.
 * @param replace Whether to replace an entry of that name.
 */
public record ReceiveCredentialRequest(String sealed, String name, String kind, boolean replace) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a replace that is not {@code true} reads as false.
     */
    public static ReceiveCredentialRequest from(final Map<String, Object> fields) {
        return new ReceiveCredentialRequest(
                RequestFields.text(fields, "sealed"),
                RequestFields.text(fields, "name"),
                RequestFields.text(fields, "kind"),
                RequestFields.flag(fields, "replace"));
    }

    /**
     * Names the request without the sealed value.
     *
     * @return The name, kind and replace, and that a sealed value is carried.
     */
    @Override
    public String toString() {
        return "ReceiveCredentialRequest[sealed=(a sealed credential), name="
                + name
                + ", kind="
                + kind
                + ", replace="
                + replace
                + "]";
    }
}
