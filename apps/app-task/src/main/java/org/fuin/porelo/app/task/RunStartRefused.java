package org.fuin.porelo.app.task;

/** A run's start that refused once the task was made, which is cleaned up already. */
final class RunStartRefused extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Not serialized: answered where it is caught. */
    private final transient RuntimeException refusal;

    RunStartRefused(final RuntimeException refusal) {
        super(refusal.getMessage(), refusal, false, false);
        this.refusal = refusal;
    }

    /**
     * Returns the refusal the run's start answered with.
     *
     * @return The refusal, to be thrown where the start's caller answers it.
     */
    RuntimeException refusal() {
        return refusal;
    }
}
