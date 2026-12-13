package org.fuin.porelo.app.egress;

/**
 * A change to a running task's reach that did not say how far it goes.
 *
 * <p>"This run only" and "this run and the project" are different intentions, and a caller that did
 * not say which it meant has none chosen for it: the change is refused before it starts.
 */
public final class ScopeMissing extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Says that no scope was given. */
    public ScopeMissing() {
        super("a change to a running task's reach names no scope");
    }
}
