package org.fuin.porelo.shield;

/** A task's block could not be acted on: its process is gone, changed, or cannot be found. */
public class EnforcementException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Constructor.
     *
     * @param message What could not be done, and why.
     */
    public EnforcementException(final String message) {
        super(message);
    }
}
