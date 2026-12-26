package org.fuin.porelo.containers;

/** A call that is not served, with what the build is told and Docker's status for it. */
final class Refused extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int status;

    /**
     * Constructor with all data.
     *
     * @param status The HTTP status.
     * @param message What the build prints; never a value the build sent that may be a secret.
     */
    Refused(final int status, final String message) {
        super(message);
        this.status = status;
    }

    /**
     * Returns the status.
     *
     * @return The HTTP status.
     */
    int status() {
        return status;
    }
}
