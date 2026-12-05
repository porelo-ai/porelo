package org.fuin.porelo.build.api;

import java.io.Serial;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The forge would not answer an administration call, or a write's fate is unknown, for a reason
 * Porelo acts on; never the forge's own text and never the token.
 */
public final class ForgeAdminRefused extends RuntimeException {

    @Serial private static final long serialVersionUID = 1L;

    /** Why, as the administration contract names it. */
    public enum Reason {

        /** The forge limits how often it is asked, and the limit is reached. */
        RATE_LIMITED("RateLimited"),

        /** The forge refused the token: expired, revoked, wrong, or without the scope it needs. */
        CREDENTIAL_REFUSED("CredentialRefused"),

        /** The forge knows no such organization, or the token may not see it. */
        NO_SUCH_ORGANIZATION("NoSuchOrganization"),

        /** The forge knows no such repository, or the token may not see it. */
        NO_SUCH_REPOSITORY("NoSuchRepository"),

        /** The forge did not answer, or answered something that is not an answer. */
        UNREACHABLE("Unreachable"),

        /**
         * A write was sent and no answer says whether it was made; Porelo reads before it sends
         * again.
         */
        WRITE_OUTCOME_UNKNOWN("WriteOutcomeUnknown");

        private final String wire;

        Reason(final String wire) {
            this.wire = wire;
        }

        /**
         * Returns the error's name on the wire, without the interface.
         *
         * @return It.
         */
        public String wire() {
            return wire;
        }

        /**
         * Returns the reason a wire name stands for.
         *
         * @param wire A fully qualified error name.
         * @return It, or {@code null} when the name is none of these.
         */
        static @Nullable Reason of(final @Nullable String wire) {
            for (final Reason reason : values()) {
                if (AdminProtocol.error(reason).equals(wire)) {
                    return reason;
                }
            }
            return null;
        }
    }

    private final Reason reason;

    private final long retryAfterSeconds;

    /**
     * Constructor.
     *
     * @param reason Why.
     */
    public ForgeAdminRefused(final Reason reason) {
        this(reason, 0);
    }

    private ForgeAdminRefused(final Reason reason, final long retryAfterSeconds) {
        super(message(reason, retryAfterSeconds));
        this.reason = reason;
        this.retryAfterSeconds = Math.max(0, retryAfterSeconds);
    }

    /** Checks the reason first, so a missing one is named rather than failing the message. */
    private static String message(final Reason reason, final long retryAfterSeconds) {
        Objects.requireNonNull(reason, "reason");
        return reason.wire()
                + (reason == Reason.RATE_LIMITED
                        ? " for " + Math.max(0, retryAfterSeconds) + " seconds"
                        : "");
    }

    /**
     * Returns a rate limit.
     *
     * @param retryAfterSeconds When asking again can succeed; 0 when the forge did not say.
     * @return The refusal.
     */
    public static ForgeAdminRefused rateLimited(final long retryAfterSeconds) {
        return new ForgeAdminRefused(Reason.RATE_LIMITED, retryAfterSeconds);
    }

    /**
     * Returns why.
     *
     * @return The reason.
     */
    public Reason reason() {
        return reason;
    }

    /**
     * Returns when asking again can succeed, for {@link Reason#RATE_LIMITED}.
     *
     * @return Seconds; 0 when the forge did not say.
     */
    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
