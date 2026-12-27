package org.fuin.porelo.gate.review;

import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * One result of a profile document as a record, its producer stamped from the channel.
 *
 * @param id The result's id at its place; null in a submission, which carries none.
 * @param thread Its thread's id at its place; null for a submitted comment, which opens one.
 * @param producer Who gave it, from the channel, never from the document.
 * @param item The comment or reply.
 * @param at When the place says it was written; null when it said none.
 * @param originalCommit The full id of the commit its thread was written against, when the place
 *     calls the thread outdated: its lines are then that time's, not the head's; null otherwise.
 */
public record ProfileItem(
        @Nullable String id,
        @Nullable String thread,
        Producer producer,
        ReviewItem item,
        @Nullable Instant at,
        @Nullable String originalCommit) {

    /**
     * Constructor for an item of a thread that is not outdated.
     *
     * @param id The result's id at its place.
     * @param thread Its thread's id at its place.
     * @param producer Who gave it.
     * @param item The comment or reply.
     * @param at When the place says it was written.
     */
    public ProfileItem(
            final @Nullable String id,
            final @Nullable String thread,
            final Producer producer,
            final ReviewItem item,
            final @Nullable Instant at) {
        this(id, thread, producer, item, at, null);
    }

    /** Refuses a missing producer or item. */
    public ProfileItem {
        Objects.requireNonNull(producer, "producer");
        Objects.requireNonNull(item, "item");
    }
}
