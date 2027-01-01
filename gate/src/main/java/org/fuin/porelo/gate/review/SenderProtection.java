package org.fuin.porelo.gate.review;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * How the task that wrote an item was held when the item was taken, in this host's own words. The
 * host judges it; nothing here decides what counts as weaker.
 *
 * @param runtime The word of the runtime its container ran under, or {@code null} when not known.
 * @param lacks The protections it did not have, or {@code null} when nothing was known.
 * @param weaker Whether the host counts it as weaker.
 */
public record SenderProtection(
        @Nullable String runtime, @Nullable List<String> lacks, boolean weaker) {

    /** A task nothing is known of, which is never taken for an ordinary one. */
    public static final SenderProtection UNKNOWN = new SenderProtection(null, null, true);

    /** Keeps the protections as given, unchangeable. */
    public SenderProtection {
        lacks = lacks == null ? null : List.copyOf(lacks);
    }

    /** Tells how a task is held. */
    @FunctionalInterface
    public interface Source {

        /**
         * Returns how a task is held now.
         *
         * @param container The task's container name.
         * @return What the host recorded; {@link #UNKNOWN} when it recorded nothing.
         */
        SenderProtection of(String container);
    }
}
