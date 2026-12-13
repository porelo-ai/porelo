package org.fuin.porelo.app.task;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code CertifyStock} asks.
 *
 * @param project The stock's project.
 * @param purpose The stock's purpose.
 * @param certificates The certificates, each a line of text.
 */
public record CertifyStockRequest(String project, String purpose, List<String> certificates) {

    /** Copies the certificates. */
    public CertifyStockRequest {
        certificates = List.copyOf(certificates);
    }

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming {@code certificates} for anything but a list of at most {@link
     *     KeyStock#COUNT_MOST} strings.
     */
    public static CertifyStockRequest from(final Map<String, Object> fields) {
        final List<String> given = RequestFields.strings(fields, "certificates");
        if (given.size() > KeyStock.COUNT_MOST) {
            throw new BadRequest("certificates");
        }
        return new CertifyStockRequest(
                RequestFields.text(fields, "project"),
                RequestFields.text(fields, "purpose"),
                given);
    }
}
