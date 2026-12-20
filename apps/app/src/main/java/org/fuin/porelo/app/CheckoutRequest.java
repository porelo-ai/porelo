package org.fuin.porelo.app;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code Checkout} asks.
 *
 * @param path The checkout, absolute and normalized.
 */
public record CheckoutRequest(String path) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static CheckoutRequest from(final Map<String, Object> fields) {
        return new CheckoutRequest(FolderRequest.absolute(RequestFields.text(fields, "path")));
    }
}
