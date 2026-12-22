package org.fuin.porelo.daemon;

import org.fuin.porelo.contracts.http.Caller;

/** The callers a test hands a method that is told who calls it. */
final class Callers {

    /** The person, as the daemon's own socket establishes every caller on it. */
    static final Caller.Owner PERSON = new Caller.Owner("person");

    private Callers() {}

    /**
     * Returns a task of project {@code uc}, as its own socket establishes it.
     *
     * @param task The task's container name.
     * @return It.
     */
    static Caller.Task task(final String task) {
        return new Caller.Task("uc", task);
    }
}
