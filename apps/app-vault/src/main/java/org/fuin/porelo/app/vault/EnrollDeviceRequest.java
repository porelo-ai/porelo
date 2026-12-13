package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code EnrollDevice} asks.
 *
 * @param name The device's name.
 * @param share The device's share, base64; a secret.
 * @param storage Where the device keeps it.
 */
public record EnrollDeviceRequest(String name, String share, String storage) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static EnrollDeviceRequest from(final Map<String, Object> fields) {
        return new EnrollDeviceRequest(
                RequestFields.text(fields, "name"),
                RequestFields.text(fields, "share"),
                RequestFields.text(fields, "storage"));
    }

    /**
     * Names the request without its share.
     *
     * @return The name and storage, and that a share is carried.
     */
    @Override
    public String toString() {
        return "EnrollDeviceRequest[name="
                + name
                + ", share=(the device's share), storage="
                + storage
                + "]";
    }
}
