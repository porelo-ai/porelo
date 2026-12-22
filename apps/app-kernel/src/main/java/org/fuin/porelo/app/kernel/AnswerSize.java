package org.fuin.porelo.app.kernel;

/**
 * How large one answer of the daemon, or one call to it, is made: what does not fit is paged or
 * refused by name, below what the HTTP library takes at all.
 */
public final class AnswerSize {

    /** The most bytes of JSON in one answer or call: 4 MiB. */
    public static final int MOST = 4 * 1024 * 1024;

    private AnswerSize() {
        throw new UnsupportedOperationException("Utility class");
    }
}
