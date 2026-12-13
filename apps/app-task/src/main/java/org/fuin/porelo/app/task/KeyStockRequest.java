package org.fuin.porelo.app.task;

import java.time.Instant;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code KeyStock} asks.
 *
 * @param project The stock's project; "" when the call named none or sent no string.
 * @param purpose The stock's purpose; "" when the call named none or sent no string.
 * @param count How many keys are wanted.
 * @param until Until when the keys are valid, as a time {@link KeyStock#until} reads.
 */
public record KeyStockRequest(String project, String purpose, long count, String until) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming {@code count} for one that is no whole number within an int, then
     *     {@code until} for one that is no time.
     */
    public static KeyStockRequest from(final Map<String, Object> fields) {
        if (!(fields.get("count") instanceof Number number
                && number.doubleValue() == number.longValue()
                && number.longValue() >= Integer.MIN_VALUE
                && number.longValue() <= Integer.MAX_VALUE)) {
            throw new BadRequest("count");
        }
        final String until = RequestFields.text(fields, "until");
        try {
            KeyStock.until(until);
        } catch (final KeyStock.BadParameter ex) {
            throw new BadRequest("until");
        }
        return new KeyStockRequest(
                RequestFields.text(fields, "project"),
                RequestFields.text(fields, "purpose"),
                number.intValue(),
                until);
    }

    /**
     * Returns until when the keys are valid.
     *
     * @return The instant.
     */
    public Instant validUntil() {
        return KeyStock.until(until);
    }
}
