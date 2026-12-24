package org.fuin.porelo.ecosystem.api;

import java.io.Serial;

/**
 * A build-tool plugin could not be started or understood: a fault of the installation, not of the
 * directory it was asked about.
 */
public final class EcosystemException extends RuntimeException {

    @Serial private static final long serialVersionUID = 1L;

    /** Why, in Porelo's own words. */
    private final String reason;

    /**
     * Constructor.
     *
     * @param message What went wrong, naming the plugin.
     */
    public EcosystemException(final String message) {
        this(message, "it gave no answer");
    }

    /**
     * Constructor with a reason a person may read.
     *
     * @param message What went wrong, naming the plugin.
     * @param reason Why, in Porelo's own words, such as {@code it ended with exit code 1}.
     */
    public EcosystemException(final String message, final String reason) {
        super(message);
        this.reason = reason;
    }

    /**
     * Constructor with a cause.
     *
     * @param message What went wrong, naming the plugin.
     * @param cause Why.
     */
    public EcosystemException(final String message, final Throwable cause) {
        super(message, cause);
        this.reason = "it could not be asked";
    }

    /**
     * Returns why it failed, fit to show a person: Porelo's own words, and of the plugin's at most
     * an error's name, while the message may repeat an answer that quotes a settings file.
     *
     * @return The reason, a clause whose subject is the plugin.
     */
    public String reason() {
        return reason;
    }
}
