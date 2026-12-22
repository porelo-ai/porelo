package org.fuin.porelo.build.api;

import java.io.Serial;

/**
 * A build reader could not be found, started or understood: a fault of the installation, not of the
 * forge.
 */
public final class BuildReaderException extends RuntimeException {

    @Serial private static final long serialVersionUID = 1L;

    private final boolean unanswered;

    /**
     * Constructor.
     *
     * @param message What went wrong, naming the reader.
     */
    public BuildReaderException(final String message) {
        this(message, false);
    }

    /**
     * Constructor with a cause.
     *
     * @param message What went wrong, naming the reader.
     * @param cause Why.
     */
    public BuildReaderException(final String message, final Throwable cause) {
        this(message, cause, false);
    }

    /** With a cause and whether no whole answer came. */
    BuildReaderException(final String message, final Throwable cause, final boolean unanswered) {
        super(message, cause);
        this.unanswered = unanswered;
    }

    /**
     * Constructor saying whether an answer came at all.
     *
     * @param message What went wrong, naming the reader.
     * @param unanswered Whether no whole answer came: not in time, or the connection ended.
     */
    public BuildReaderException(final String message, final boolean unanswered) {
        super(message);
        this.unanswered = unanswered;
    }

    /**
     * Says whether no whole answer came, so that it says nothing about what the reader found.
     *
     * @return {@code true} if none came in time or the connection ended before it was whole.
     */
    public boolean unanswered() {
        return unanswered;
    }
}
