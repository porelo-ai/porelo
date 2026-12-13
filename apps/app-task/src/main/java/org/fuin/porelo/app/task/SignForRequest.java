package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code SignFor} asks.
 *
 * @param service The service the request is signed for; "" when none or no string was sent.
 * @param bytes The request's bytes in Base64; "" when none or no string was sent.
 */
public record SignForRequest(String service, String bytes) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static SignForRequest from(final Map<String, Object> fields) {
        return new SignForRequest(
                RequestFields.text(fields, "service"), RequestFields.text(fields, "bytes"));
    }
}
