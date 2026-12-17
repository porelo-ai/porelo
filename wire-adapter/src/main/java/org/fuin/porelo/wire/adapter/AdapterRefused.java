package org.fuin.porelo.wire.adapter;

import java.io.Serial;
import java.util.Objects;

/**
 * Porelo refuses an adapter by its describe, or refuses to lend it a credential, before any call;
 * the message names the adapter and the point, never a secret.
 */
public final class AdapterRefused extends RuntimeException {

    @Serial private static final long serialVersionUID = 1L;

    /** Why. */
    public enum Reason {

        /** A service lacks a function its contract makes mandatory. */
        LACKS_FUNCTION("AdapterLacksFunction"),

        /** A service names a contract or a version Porelo does not speak. */
        VERSION_UNKNOWN("AdapterVersionUnknown"),

        /**
         * A service names a function its contract does not know, or one of a later minor than the
         * service describes.
         */
        FUNCTION_UNKNOWN("AdapterFunctionUnknown"),

        /** A credential's kind is not one the service takes; its secret was not read. */
        CREDENTIAL_KIND_REFUSED("CredentialKindRefused"),

        /** The describe is not one: a part is missing, empty or of the wrong form. */
        DESCRIBE_MALFORMED("AdapterDescribeMalformed"),

        /**
         * A service names Porelo's contract and major at a higher minor than Porelo serves: the
         * adapter is newer than this Porelo.
         */
        TOO_NEW("AdapterTooNew");

        private final String wire;

        Reason(final String wire) {
            this.wire = wire;
        }

        /**
         * Returns the name Porelo's messages and the daemon's errors use.
         *
         * @return The name.
         */
        public String wire() {
            return wire;
        }
    }

    private final Reason reason;

    /**
     * Refuses for a reason.
     *
     * @param reason Why.
     * @param message What, naming the adapter and the point.
     */
    public AdapterRefused(final Reason reason, final String message) {
        super(Objects.requireNonNull(message, "message"));
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    /**
     * Returns why.
     *
     * @return The reason.
     */
    public Reason reason() {
        return reason;
    }
}
