package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code VerifySignature} asks; each field is "" when the call sent no string.
 *
 * @param service The service whose request was signed.
 * @param project The project the signing task belongs to.
 * @param bytes The signed bytes, in base64 or base64url.
 * @param signature The signature, in base64 or base64url.
 */
public record VerifySignatureRequest(
        String service, String project, String bytes, String signature) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; whether its values are a service, a project and base64 is judged by the
     *     method, in its order.
     */
    public static VerifySignatureRequest from(final Map<String, Object> fields) {
        return new VerifySignatureRequest(
                RequestFields.text(fields, "service"),
                RequestFields.text(fields, "project"),
                RequestFields.text(fields, "bytes"),
                RequestFields.text(fields, "signature"));
    }
}
