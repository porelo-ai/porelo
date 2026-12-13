package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Certify} asks: the person's answer to a waiting start.
 *
 * @param start The waiting start; "" when the call named none or sent no string.
 * @param certificate The certificate's line, or {@code null} when none or no string was sent.
 * @param refused The words it was refused with, or {@code null} when none or no string was sent.
 */
public record CertifyRequest(String start, @Nullable String certificate, @Nullable String refused) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static CertifyRequest from(final Map<String, Object> fields) {
        return new CertifyRequest(
                RequestFields.text(fields, "start"),
                RequestFields.optionalText(fields, "certificate"),
                RequestFields.optionalText(fields, "refused"));
    }
}
