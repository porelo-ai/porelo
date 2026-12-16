package org.fuin.porelo.core.net;

import org.jspecify.annotations.Nullable;

/**
 * The account's added git trust could not be set up. A caller shows a person only its {@link
 * #reason()}, with the file it recomputes for that reason; the message is for logs, as it can hold
 * the text of the failure beneath.
 */
public final class GitTrustRefused extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    /** What could not be set up. */
    public enum Reason {

        /** None of the system's CA bundles is there to add the account's certificates to. */
        NO_SYSTEM_BUNDLE,

        /** The system's CA bundle cannot be read as certificates. */
        SYSTEM_BUNDLE_UNREADABLE,

        /** The account's added certificates cannot be read, or the file holds none. */
        ACCOUNT_CERTIFICATES_UNREADABLE,

        /** The combined bundle git is pointed at cannot be written. */
        BUNDLE_NOT_WRITTEN
    }

    private final Reason reason;

    /**
     * Creates the refusal.
     *
     * @param reason What could not be set up.
     * @param message The details, for logs.
     * @param cause The failure beneath, if any.
     */
    public GitTrustRefused(
            final Reason reason, final String message, final @Nullable Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    /**
     * Returns what could not be set up.
     *
     * @return The reason.
     */
    public Reason reason() {
        return reason;
    }
}
