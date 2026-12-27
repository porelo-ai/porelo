package org.fuin.porelo.gate.review;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * An item as the host keeps it: its id, its thread, the host's stamps and what the producer gave.
 *
 * @param guid The item's own id.
 * @param thread The thread it belongs to.
 * @param origin The host's stamps.
 * @param item What the producer gave, unchanged.
 * @param at When the host kept it, in whole seconds; null for an item kept before items carried a
 *     time.
 * @param originalCommit The full id of the commit its thread was written against, when the place
 *     calls the thread outdated: its lines are then that time's, not the head's; null otherwise.
 */
public record Kept(
        String guid,
        String thread,
        Origin origin,
        ReviewItem item,
        @Nullable Instant at,
        @Nullable String originalCommit) {

    private static final String COMMIT = "[0-9a-f]{40}|[0-9a-f]{64}";

    /**
     * Constructor for an item of a thread that is not outdated.
     *
     * @param guid The item's own id.
     * @param thread The thread it belongs to.
     * @param origin The host's stamps.
     * @param item What the producer gave.
     * @param at When the host kept it.
     */
    public Kept(
            final String guid,
            final String thread,
            final Origin origin,
            final ReviewItem item,
            final @Nullable Instant at) {
        this(guid, thread, origin, item, at, null);
    }

    /**
     * Constructor for an item without a time, as a stand-in keeps one.
     *
     * @param guid The item's own id.
     * @param thread The thread it belongs to.
     * @param origin The host's stamps.
     * @param item What the producer gave.
     */
    public Kept(
            final String guid, final String thread, final Origin origin, final ReviewItem item) {
        this(guid, thread, origin, item, null, null);
    }

    /**
     * Refuses a missing part, an original commit not written in full or beside a suggestion, and
     * cuts the time to whole seconds.
     */
    public Kept {
        Objects.requireNonNull(guid, "guid");
        Objects.requireNonNull(thread, "thread");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(item, "item");
        if (guid.isBlank()) {
            throw new IllegalArgumentException("guid is blank");
        }
        if (thread.isBlank()) {
            throw new IllegalArgumentException("thread is blank");
        }
        if (item instanceof ThreadResolve) {
            throw new IllegalArgumentException("a resolve sets its thread's state; it is not kept");
        }
        if (item instanceof ReviewReply reply && !reply.thread().equals(thread)
                || item instanceof ForgeReply forge && !forge.thread().equals(thread)) {
            throw new IllegalArgumentException("a reply kept in another thread than it names");
        }
        requireOriginal(item, originalCommit);
        if (at != null) {
            at = at.truncatedTo(ChronoUnit.SECONDS);
        }
    }

    /**
     * Refuses an original commit that is not a full commit id, or one of a comment with a
     * suggestion, since the lines it would replace are gone.
     */
    static void requireOriginal(final ReviewItem item, final @Nullable String originalCommit) {
        if (originalCommit == null) {
            return;
        }
        if (!originalCommit.matches(COMMIT)) {
            throw new IllegalArgumentException("originalCommit is not a full commit id");
        }
        if (item instanceof ReviewComment comment && comment.suggestion() != null) {
            throw new IllegalArgumentException("an outdated comment carries no suggestion");
        }
    }
}
