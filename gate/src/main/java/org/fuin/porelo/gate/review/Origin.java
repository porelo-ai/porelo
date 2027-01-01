package org.fuin.porelo.gate.review;

import java.util.Objects;

/**
 * What the host stamps on an item, apart from what its producer gave. Source level and risk class
 * are later fields.
 *
 * @param producer Who gave it, by channel.
 * @param unsigned The host's own word that no certified key signed the message the item came in;
 *     only a task's item can carry it.
 * @param weaker The host's own word that the task ran with less protection than Porelo's own, or
 *     that nothing is known of it; only a task's item can carry it.
 */
public record Origin(Producer producer, boolean unsigned, boolean weaker) {

    /** Refuses a missing producer, and a task's mark on an owner or forge account's item. */
    public Origin {
        Objects.requireNonNull(producer, "producer");
        if (unsigned && !(producer instanceof Task)) {
            throw new IllegalArgumentException(
                    "only a task's item is unsigned: " + producer.words());
        }
        if (weaker && !(producer instanceof Task)) {
            throw new IllegalArgumentException(
                    "only a task's item is marked weaker: " + producer.words());
        }
    }

    /**
     * Returns the stamps of a producer. Build an origin through this, never the constructor, so a
     * later field (source level, risk class) changes no caller.
     *
     * @param producer Who gave it.
     * @return Its origin.
     */
    public static Origin of(final Producer producer) {
        return new Origin(producer, false, false);
    }

    /**
     * Returns the stamps of a task's item whose message no certified key signed.
     *
     * @param producer The task that gave it.
     * @return Its origin, marked unsigned.
     */
    public static Origin unsigned(final Producer producer) {
        return new Origin(producer, true, false);
    }

    /**
     * Returns these stamps with the host's word on how the task was held.
     *
     * @param held Whether it ran with less protection than Porelo's own.
     * @return The same origin, saying so.
     */
    public Origin markedWeaker(final boolean held) {
        return new Origin(producer, unsigned, held);
    }
}
