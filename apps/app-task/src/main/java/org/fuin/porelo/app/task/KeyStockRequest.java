package org.fuin.porelo.app.task;

import java.time.Instant;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code KeyStock} asks.
 *
 * @param project The stock's project.
 * @param purpose The stock's purpose.
 * @param count How many keys are wanted.
 * @param until Until when the keys are valid, as a time {@link KeyStock#until} reads.
 * @param release What the keys are released for, the contract's {@code StockRelease}.
 */
public record KeyStockRequest(
        String project, String purpose, long count, String until, StockRelease release) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming {@code count} for one that is no whole number within an int, then
     *     {@code until} for one that is no time, then {@code release} for one that is absent or not
     *     of its type.
     */
    public static KeyStockRequest from(final Map<String, Object> fields) {
        final int count = RequestFields.wholeInt(fields, "count");
        final String until = RequestFields.text(fields, "until");
        try {
            KeyStock.until(until);
        } catch (final KeyStock.BadParameter ex) {
            throw new BadRequest("until");
        }
        final StockRelease release = RequestFields.object(fields, "release", StockRelease::from);
        return new KeyStockRequest(
                RequestFields.text(fields, "project"),
                RequestFields.text(fields, "purpose"),
                count,
                until,
                release);
    }

    /**
     * Returns the release the keys are signed for, as a stock takes it.
     *
     * @return The release.
     * @throws KeyStock.BadParameter Naming {@code project} or {@code purpose}, then {@code release}
     *     for one that cannot be signed in.
     */
    public KeyRelease keyRelease() {
        return KeyStock.release(
                project, purpose, release.work(), release.repositories(), release.wholeProject());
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
