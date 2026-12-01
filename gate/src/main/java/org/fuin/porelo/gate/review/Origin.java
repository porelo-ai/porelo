package org.fuin.porelo.gate.review;

import java.util.Objects;

/**
 * What the host stamps on an item, apart from what its producer gave. Source level and risk class
 * are later fields.
 *
 * @param producer Who gave it, by channel.
 * @param unsigned The host's own word that no certified key signed the message the item came in;
 *     only a task's item can carry it.
 */
public record Origin(Producer producer, boolean unsigned) {

    /** Refuses a missing producer, and an unsigned mark on an owner or forge account's item. */
    public Origin {
        Objects.requireNonNull(producer, "producer");
        if (unsigned && !(producer instanceof Task)) {
            throw new IllegalArgumentException(
                    "only a task's item is unsigned: " + producer.words());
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
        return new Origin(producer, false);
    }

    /**
     * Returns the stamps of a task's item whose message no certified key signed.
     *
     * @param producer The task that gave it.
     * @return Its origin, marked unsigned.
     */
    public static Origin unsigned(final Producer producer) {
        return new Origin(producer, true);
    }
}
