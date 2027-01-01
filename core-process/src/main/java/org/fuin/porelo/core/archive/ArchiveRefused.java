package org.fuin.porelo.core.archive;

/** An archive that is not read, since it is damaged or can be taken in more than one meaning. */
public final class ArchiveRefused extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String why;

    private final boolean early;

    /**
     * Constructor with all data.
     *
     * @param said Why, as whoever sent the archive is told it: it may name an entry.
     * @param why Why, in words that hold nothing of the archive.
     * @param early Whether it only ended too early, as one does whose program failed.
     */
    private ArchiveRefused(final String said, final String why, final boolean early) {
        super("the archive is refused: " + said);
        this.why = why;
        this.early = early;
    }

    static ArchiveRefused of(final String why) {
        return new ArchiveRefused(why, why, false);
    }

    static ArchiveRefused naming(final String said, final String why) {
        return new ArchiveRefused(said, why, false);
    }

    static ArchiveRefused early() {
        return new ArchiveRefused("it ends early", "it ends early", true);
    }

    /**
     * Returns why, for a message that may hold nothing of the archive.
     *
     * @return The reason, without the name of an entry or an extension.
     */
    public String why() {
        return why;
    }

    /**
     * Tells whether the archive only ended too early.
     *
     * @return Whether what came of it was in order.
     */
    public boolean endedEarly() {
        return early;
    }
}
