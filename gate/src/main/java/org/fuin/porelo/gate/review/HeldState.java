package org.fuin.porelo.gate.review;

/**
 * Where a held item stands. {@link #UNDECIDED} awaits the owner account, and so does a released
 * item that did not arrive: {@link #NOT_DELIVERED} and {@link #OUTCOME_UNKNOWN}. Those two outlive
 * a later run of their task, as a released item does; only an undecided one lapses.
 */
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
     * A released item its place refused, with the place's reason; never written again by itself,
     * but the owner account's to decide again.
     */
    NOT_DELIVERED,
    /** A released item the place asked to wait for; written again once its retry time passed. */
    RETRY,
    /**
     * A released item whose write was sent and no answer says whether it was written; never retried
     * nor released again, as it could stand there twice, and the owner account's to take off.
     */
    OUTCOME_UNKNOWN;

    /**
     * Says whether nothing is left to decide or to send of an item in this state. One that is being
     * sent is not settled, though a crash may have left it so for good, nor is one that did not
     * arrive, until the owner account decided on it again.
     *
     * @return Whether it is settled.
     */
    boolean settled() {
        return switch (this) {
            case UNDECIDED, RELEASED, SENDING, RETRY, NOT_DELIVERED, OUTCOME_UNKNOWN -> false;
            case REFUSED, PASSED, DISMISSED, LAPSED, DELIVERED -> true;
        };
    }

    /**
     * Says whether an item in this state awaits the owner account: for its first decision, or for
     * another one since it was released and did not arrive.
     *
     * @return Whether it does.
     */
    public boolean awaitsOwner() {
        return this == UNDECIDED || this == NOT_DELIVERED || this == OUTCOME_UNKNOWN;
    }

    /**
     * Says whether an item in this state may take a decision. One that may have gone out is never
     * released again.
     *
     * @param decision The decision.
     * @return Whether it may.
     */
    boolean takes(final Decision decision) {
        return awaitsOwner() && (this != OUTCOME_UNKNOWN || decision == Decision.REFUSE);
    }

    /**
     * Says whether the text of an item in this state may still be changed.
     *
     * @return Whether it may.
     */
    boolean editable() {
        return this == UNDECIDED || this == NOT_DELIVERED;
    }
}
