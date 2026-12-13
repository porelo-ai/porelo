package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;

import java.util.Map;
import java.util.function.Function;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.wire.varlink.VarlinkException;

/**
 * Says the vault area's refusals of a request's reading as the contract's errors.
 *
 * <p>A request record of the part reads its fields and also checks the credential's instance,
 * holder and source as it reads them, in the order source, instance, exception, holder; a value no
 * credential can have is answered {@code Failed} with the check's own words, never a value.
 */
final class VaultRefusals {

    private VaultRefusals() {}

    /**
     * Reads a declaration, saying a credential's refusal as {@code Failed}.
     *
     * @param <R> The request record.
     * @param reader The record's reading.
     * @return The same reading, its refusals said as errors.
     */
    static <R extends Record> Function<Map<String, Object>, R> declaring(
            final Function<Map<String, Object>, R> reader) {
        return fields -> {
            try {
                return reader.apply(fields);
            } catch (CredentialException ex) {
                throw failed(ex);
            }
        };
    }

    /**
     * Reads a need, saying a credential's refusal or a need that names both or neither of instance
     * and address as {@code Failed}.
     *
     * @param <R> The request record.
     * @param reader The record's reading.
     * @return The same reading, its refusals said as errors.
     */
    static <R extends Record> Function<Map<String, Object>, R> checking(
            final Function<Map<String, Object>, R> reader) {
        return fields -> {
            try {
                return reader.apply(fields);
            } catch (CredentialException | IllegalArgumentException ex) {
                throw failed(ex);
            }
        };
    }

    private static VarlinkException failed(final RuntimeException ex) {
        return new VarlinkException(
                INTERFACE + ".Failed", Map.of("message", String.valueOf(ex.getMessage())));
    }
}
