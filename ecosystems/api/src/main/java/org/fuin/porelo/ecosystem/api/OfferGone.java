package org.fuin.porelo.ecosystem.api;

import java.io.Serial;

/**
 * The secret of an offer cannot be given: its id is no longer in the settings, or the person types
 * it, or the settings hold no plain secret for it.
 */
public final class OfferGone extends RuntimeException {

    @Serial private static final long serialVersionUID = 1L;

    private final String id;

    /**
     * Constructor.
     *
     * @param id The offer's id.
     */
    public OfferGone(final String id) {
        super("the offer '" + id + "' is gone");
        this.id = id;
    }

    /**
     * Returns the offer's id.
     *
     * @return It.
     */
    public String id() {
        return id;
    }
}
