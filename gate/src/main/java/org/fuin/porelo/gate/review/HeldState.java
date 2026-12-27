package org.fuin.porelo.gate.review;

/** Where a held item stands; only {@link #UNDECIDED} awaits the owner account. */
public enum HeldState {
    /** Waiting for the owner account's decision. */
    UNDECIDED,
    /** An outgoing item released, not yet written to its place. */
    RELEASED,
    /** An outgoing item refused by the owner account; it goes nowhere. */
    REFUSED,
    /** An incoming item passed to the run. */
    PASSED,
    /** An incoming item dismissed; the run never sees it. */
    DISMISSED,
    /** Undecided when a later run of its task began at its place; it can no longer be decided. */
    LAPSED,
    /**
     * A released item handed to its place's write, its answer not yet marked; one left so, by a
     * crash or a mark that failed, is shown as it is and never written again by itself.
     */
    SENDING,
    /** A released item written to its place. */
    DELIVERED,
    /**
     * A released item its place refused, with the place's reason; never written again by itself.
     */
    NOT_DELIVERED,
    /** A released item the place asked to wait for; written again once its retry time passed. */
    RETRY,
    /**
     * A released item whose write was sent and no answer says whether it was written; never
     * retried.
     */
    OUTCOME_UNKNOWN;

    /**
     * Says whether nothing is left to decide or to send of an item in this state. One that is being
     * sent is not settled, though a crash may have left it so for good; one its place refused, or
     * whose outcome is unknown, is: neither is ever written again.
     *
     * @return Whether it is settled.
     */
    boolean settled() {
        return switch (this) {
            case UNDECIDED, RELEASED, SENDING, RETRY -> false;
            case REFUSED, PASSED, DISMISSED, LAPSED, DELIVERED, NOT_DELIVERED, OUTCOME_UNKNOWN ->
                    true;
        };
    }
}
