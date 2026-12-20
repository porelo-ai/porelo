package org.fuin.porelo.gate;

/** Landed work a new task cannot start on, refused before anything of the task is made. */
public final class LandedBaseRefused extends GateException {

    private static final long serialVersionUID = 1L;

    private final boolean moved;

    LandedBaseRefused(final String message, final boolean moved) {
        super(message);
        this.moved = moved;
    }

    /**
     * Returns whether the work is there and only another commit than the one named.
     *
     * @return False when there is none to start on, or the start does not say which.
     */
    public boolean moved() {
        return moved;
    }
}
