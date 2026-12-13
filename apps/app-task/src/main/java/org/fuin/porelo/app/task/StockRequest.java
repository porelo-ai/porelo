package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call that names a key stock and nothing else asks: {@code EndStock} and {@code StockLeft}.
 *
 * @param project The stock's project; "" when the call named none or sent no string.
 * @param purpose The stock's purpose; "" when the call named none or sent no string.
 */
public record StockRequest(String project, String purpose) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static StockRequest from(final Map<String, Object> fields) {
        return new StockRequest(
                RequestFields.text(fields, "project"), RequestFields.text(fields, "purpose"));
    }
}
