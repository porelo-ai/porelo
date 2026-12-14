package org.fuin.porelo.app.model;

/** What an interface can say about a project's task image. */
public enum Readiness {

    /** No image. The first task here spends minutes building before anything happens. */
    ABSENT,

    /** An image built from this project file as it stands. */
    READY,

    /**
     * An image built before the project file changed under it.
     *
     * <p>The state that could not be answered at all until the image began recording what it was
     * built from: work would start, run in something that was not what the file describes, and
     * nothing would say so.
     */
    STALE,

    /**
     * An image exists and does not say what it was built from.
     *
     * <p>Built by a Porelo that wrote no recipe label. Not stale - nothing here knows either way -
     * and reporting it as stale would send somebody rebuilding for no reason.
     */
    UNKNOWN
}
