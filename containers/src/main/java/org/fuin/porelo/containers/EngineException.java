package org.fuin.porelo.containers;

/** What podman was asked for and did not do, in its own words. */
public class EngineException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Constructor with a message.
     *
     * @param message What was asked and what podman said, without a variable's value.
     */
    public EngineException(final String message) {
        super(message);
    }

    /**
     * Constructor with a message and its cause.
     *
     * @param message What was asked.
     * @param cause Why it could not be.
     */
    public EngineException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
