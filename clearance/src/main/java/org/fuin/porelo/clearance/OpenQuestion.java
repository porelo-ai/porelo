package org.fuin.porelo.clearance;

/** One question put to a person, told how it ended: never what was asked or answered. */
@FunctionalInterface
public interface OpenQuestion {

    /** How a question ended. */
    enum Ending {
        /** A person answered, with yes or no, at the desktop or from a client. */
        ANSWERED,
        /** No answer came in its time, or the wait for it was called off. */
        UNANSWERED,
        /** It could not be put to anybody. */
        FAILED
    }

    /**
     * Told once, after the decision has taken effect.
     *
     * @param ending How it ended.
     */
    void over(Ending ending);
}
