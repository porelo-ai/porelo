package org.fuin.porelo.app.model;

import java.nio.file.Path;

/** What a checkout is known by when its ecosystem adapters are asked about it. */
public final class CheckoutProject {

    private CheckoutProject() {}

    /**
     * Returns what a checkout is known by: a usable origin, else its own path.
     *
     * @param origin The checkout's origin, without a credential, or "".
     * @param top The checkout's top directory.
     * @return The upstream.
     */
    public static String upstream(final String origin, final Path top) {
        return !origin.isEmpty() && !origin.contains("?") && !origin.contains("#")
                ? origin
                : top.toString();
    }
}
