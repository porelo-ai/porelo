package org.fuin.porelo.ecosystem.api;

import java.util.List;

/**
 * What a build tool's settings hold of credentials: those offered, and those left out with the
 * reason.
 *
 * @param offers The credentials that can be stored.
 * @param notOffered The ones that cannot, each with why.
 */
public record Offers(List<Offer> offers, List<NotOffered> notOffered) {

    /** Constructor. */
    public Offers {
        offers = List.copyOf(offers);
        notOffered = List.copyOf(notOffered);
    }

    /**
     * Returns none.
     *
     * @return No offer and nothing left out.
     */
    public static Offers none() {
        return new Offers(List.of(), List.of());
    }
}
