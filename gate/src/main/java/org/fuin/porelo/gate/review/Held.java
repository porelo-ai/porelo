package org.fuin.porelo.gate.review;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * An item held for the owner account's decision, bound to its run, its place, the commit the run
 * pinned and the digest of its exact content, so a decision reaches only what was shown.
 *
 * @param id The hold's own id.
 * @param direction Outgoing from the run, or incoming to it.
 * @param task The task whose run it belongs to.
 * @param run The run's number at the place.
 * @param place The place's name.
 * @param commit The commit the run pinned, in full; an outgoing item is written against it.
 * @param item The item, unchanged.
 * @param received An incoming item as its place gave it: its id and thread there, its producer (the
 *     forge account) and its time; null for an outgoing one, which the task wrote.
 * @param digest The SHA-256 of the item's canonical content, in lowercase hex.
 * @param at When it was held, in whole seconds, UTC.
 * @param state Where it stands.
 * @param reason The place's reason for {@link HeldState#NOT_DELIVERED}, or the rule an incoming
 *     item was withheld by; null otherwise.
 * @param retryAt When a {@link HeldState#RETRY} item may be written again; null otherwise.
 * @param unsigned Whether no certified key signed the message an outgoing item came in: its task
 *     has none, so this host's own word is that it came through the task's mailbox, nothing more.
 *     Never set on an incoming item.
 * @param releasedBy Who released an outgoing item: the owner account or the holding rule, kept
 *     through every state of its write and never part of its digest; null before a release, for an
 *     incoming item and where the store does not know it.
 * @param ruleProject The project whose class the holding rule judged when it released the item, so
 *     its sending can ask that class again; set exactly when {@code releasedBy} is {@link
 *     Releaser#RULE}.
 * @param edited Whether the owner account changed the text of an outgoing comment or reply while it
 *     was held; the item and its digest are then the changed one's. Never part of the digest.
 * @param compared What its run compared the commit with; null for an item held before that was
 *     kept. Never part of the digest.
 * @param protection How the task that wrote an outgoing item was held when it was taken, kept
 *     through every state and never part of the digest; null for an incoming item and where the
 *     store does not know it.
 */
public record Held(
        String id,
        Direction direction,
        String task,
        int run,
        String place,
        String commit,
        ReviewItem item,
        @Nullable Kept received,
        String digest,
        Instant at,
        HeldState state,
        @Nullable String reason,
        @Nullable Instant retryAt,
        boolean unsigned,
        @Nullable Releaser releasedBy,
        @Nullable String ruleProject,
        boolean edited,
        @Nullable Compared compared,
        @Nullable SenderProtection protection) {

    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

    /**
     * Refuses a blank id, task or place, a run below 1, a commit not in full, a digest that is no
     * SHA-256, an incoming item without what its place gave or an outgoing one with it, an incoming
     * item without its rule, an outgoing one with a reason in any state but {@link
     * HeldState#NOT_DELIVERED} or without one in it, a blank reason, a state that is not one of its
     * direction (a write's states are an outgoing item's, passed and dismissed an incoming one's),
     * a retry time on any state but {@link HeldState#RETRY}, an incoming item marked unsigned, and
     * a releaser on a state no release leads to, and a project the rule judged on an item the rule
     * did not release or none on one it did, an incoming item or a resolve marked edited, and an
     * incoming item that says how a task was held.
     */
    public Held {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(place, "place");
        Objects.requireNonNull(commit, "commit");
        Objects.requireNonNull(item, "item");
        Objects.requireNonNull(digest, "digest");
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(state, "state");
        if (id.isBlank() || task.isBlank() || place.isBlank()) {
            throw new IllegalArgumentException("a held item names its id, task and place");
        }
        if (run < 1) {
            throw new IllegalArgumentException("a run is counted from 1");
        }
        if (!COMMIT.matcher(commit).matches()) {
            throw new IllegalArgumentException("the pinned commit is not a full commit id");
        }
        if (!DIGEST.matcher(digest).matches()) {
            throw new IllegalArgumentException("the digest is not a SHA-256 in lowercase hex");
        }
        if ((direction == Direction.INCOMING) != (received != null)) {
            throw new IllegalArgumentException(
                    "an incoming item carries what its place gave, an outgoing one nothing");
        }
        if (direction == Direction.INCOMING && item instanceof ThreadResolve) {
            throw new IllegalArgumentException("a resolve comes only from a task's run");
        }
        if (received != null && !received.item().equals(item)) {
            throw new IllegalArgumentException("an incoming item is the one its place gave");
        }
        if (reason != null && reason.isBlank()) {
            throw new IllegalArgumentException("a reason is not blank");
        }
        if (direction == Direction.INCOMING
                ? reason == null
                : (state == HeldState.NOT_DELIVERED) != (reason != null)) {
            throw new IllegalArgumentException(
                    "an incoming item names the rule it was withheld by, an outgoing one only the"
                            + " reason its place did not take it");
        }
        if (!fits(state, direction)) {
            throw new IllegalArgumentException("a held item " + direction + " is never " + state);
        }
        if ((state == HeldState.RETRY) != (retryAt != null)) {
            throw new IllegalArgumentException("a retry time is given exactly when retried");
        }
        if (unsigned && direction == Direction.INCOMING) {
            throw new IllegalArgumentException("only an outgoing item is marked unsigned");
        }
        if (releasedBy != null && !afterRelease(state)) {
            throw new IllegalArgumentException("an item " + state + " was released by nobody");
        }
        if ((releasedBy == Releaser.RULE) != (ruleProject != null)
                || ruleProject != null && ruleProject.isBlank()) {
            throw new IllegalArgumentException(
                    "an item the rule released names the project it judged, any other none");
        }
        if (edited && (direction == Direction.INCOMING || item instanceof ThreadResolve)) {
            throw new IllegalArgumentException("only an outgoing comment or reply is edited");
        }
        if (protection != null && direction == Direction.INCOMING) {
            throw new IllegalArgumentException("only an outgoing item was written by a task");
        }
        at = at.truncatedTo(ChronoUnit.SECONDS);
        if (retryAt != null) {
            retryAt = retryAt.truncatedTo(ChronoUnit.SECONDS);
        }
    }

    /**
     * An item whose releaser is not known: every field but who released it.
     *
     * @param id The hold's own id.
     * @param direction Outgoing from the run, or incoming to it.
     * @param task The task whose run it belongs to.
     * @param run The run's number at the place.
     * @param place The place's name.
     * @param commit The commit the run pinned, in full.
     * @param item The item, unchanged.
     * @param received What its place gave an incoming item; null for an outgoing one.
     * @param digest The SHA-256 of the item's canonical content, in lowercase hex.
     * @param at When it was held.
     * @param state Where it stands.
     * @param reason The place's reason or the rule; null otherwise.
     * @param retryAt When a retried item may be written again; null otherwise.
     * @param unsigned Whether no certified key signed it.
     */
    public Held(
            final String id,
            final Direction direction,
            final String task,
            final int run,
            final String place,
            final String commit,
            final ReviewItem item,
            final @Nullable Kept received,
            final String digest,
            final Instant at,
            final HeldState state,
            final @Nullable String reason,
            final @Nullable Instant retryAt,
            final boolean unsigned) {
        this(
                id, direction, task, run, place, commit, item, received, digest, at, state, reason,
                retryAt, unsigned, null, null, false, null, null);
    }

    /**
     * An item a certified key signed, or an incoming one: every field but the mark.
     *
     * @param id The hold's own id.
     * @param direction Outgoing from the run, or incoming to it.
     * @param task The task whose run it belongs to.
     * @param run The run's number at the place.
     * @param place The place's name.
     * @param commit The commit the run pinned, in full.
     * @param item The item, unchanged.
     * @param received What its place gave an incoming item; null for an outgoing one.
     * @param digest The SHA-256 of the item's canonical content, in lowercase hex.
     * @param at When it was held.
     * @param state Where it stands.
     * @param reason The place's reason or the rule; null otherwise.
     * @param retryAt When a retried item may be written again; null otherwise.
     */
    public Held(
            final String id,
            final Direction direction,
            final String task,
            final int run,
            final String place,
            final String commit,
            final ReviewItem item,
            final @Nullable Kept received,
            final String digest,
            final Instant at,
            final HeldState state,
            final @Nullable String reason,
            final @Nullable Instant retryAt) {
        this(
                id, direction, task, run, place, commit, item, received, digest, at, state, reason,
                retryAt, false);
    }

    /**
     * Returns this item with what its run compared its commit with, keeping everything else.
     *
     * @param with What it was compared with, or null when that is not known.
     * @return The same item, naming it.
     */
    public Held comparedWith(final @Nullable Compared with) {
        return new Held(
                id,
                direction,
                task,
                run,
                place,
                commit,
                item,
                received,
                digest,
                at,
                state,
                reason,
                retryAt,
                unsigned,
                releasedBy,
                ruleProject,
                edited,
                with,
                protection);
    }

    /**
     * Returns this item with how the task that wrote it was held, keeping everything else.
     *
     * @param sender How it was held, or null when that is not known.
     * @return The same item, naming it.
     */
    public Held writtenUnder(final @Nullable SenderProtection sender) {
        return new Held(
                id,
                direction,
                task,
                run,
                place,
                commit,
                item,
                received,
                digest,
                at,
                state,
                reason,
                retryAt,
                unsigned,
                releasedBy,
                ruleProject,
                edited,
                compared,
                sender);
    }

    /**
     * Returns whether a task held weaker wrote it.
     *
     * @return {@code true} also for an outgoing item without a record of it, which is never taken
     *     for an ordinary one; {@code false} for an incoming item, which no task wrote.
     */
    public boolean weaker() {
        return direction == Direction.OUTGOING && (protection == null || protection.weaker());
    }

    // The states a release leads to: released itself and every state of its write.
    private static boolean afterRelease(final HeldState state) {
        return switch (state) {
            case RELEASED, SENDING, DELIVERED, NOT_DELIVERED, RETRY, OUTCOME_UNKNOWN -> true;
            case UNDECIDED, LAPSED, REFUSED, PASSED, DISMISSED -> false;
        };
    }

    // A write's states are an outgoing item's, a run's an incoming one's; the rest are both's.
    private static boolean fits(final HeldState state, final Direction direction) {
        return switch (state) {
            case UNDECIDED, LAPSED -> true;
            case PASSED, DISMISSED -> direction == Direction.INCOMING;
            case RELEASED, REFUSED, SENDING, DELIVERED, NOT_DELIVERED, RETRY, OUTCOME_UNKNOWN ->
                    direction == Direction.OUTGOING;
        };
    }

    /**
     * Returns who wrote an incoming item, as {@code HeldItem.from} carries it: a forge account's
     * name alone.
     *
     * @return The name, or null for an outgoing item or one whose producer is no forge account.
     */
    public @Nullable String from() {
        return received != null && received.origin().producer() instanceof ForgeAccount account
                ? account.name()
                : null;
    }

    /**
     * Returns the commit an incoming comment's lines are of when its place calls the thread
     * outdated.
     *
     * @return The commit, in full, or null when the lines are of {@link #commit()}.
     */
    public @Nullable String originalCommit() {
        return received == null ? null : received.originalCommit();
    }

    /**
     * Returns this item in another state, keeping everything else, its mark and its releaser
     * included.
     *
     * @param next The new state.
     * @param why The place's reason or the rule, or null.
     * @param retry The retry time for {@link HeldState#RETRY}, else null.
     * @return The same item, now in that state.
     */
    public Held in(
            final HeldState next, final @Nullable String why, final @Nullable Instant retry) {
        return new Held(
                id,
                direction,
                task,
                run,
                place,
                commit,
                item,
                received,
                digest,
                at,
                next,
                why,
                retry,
                unsigned,
                releasedBy,
                ruleProject,
                edited,
                compared,
                protection);
    }

    /**
     * Returns this item released by the owner account's decision, keeping everything else.
     *
     * @return The same item, now {@link HeldState#RELEASED} by {@link Releaser#OWNER}.
     * @throws IllegalArgumentException For an incoming item, which is never released.
     */
    public Held releasedByOwner() {
        return released(Releaser.OWNER, null);
    }

    /**
     * Returns this item released by the holding rule, keeping everything else.
     *
     * @param project The project whose class the rule judged.
     * @return The same item, now {@link HeldState#RELEASED} by {@link Releaser#RULE}.
     * @throws IllegalArgumentException For an incoming item, which is never released, or a blank
     *     project.
     */
    public Held releasedByRule(final String project) {
        return released(Releaser.RULE, Objects.requireNonNull(project, "project"));
    }

    private Held released(final Releaser by, final @Nullable String judged) {
        return new Held(
                id,
                direction,
                task,
                run,
                place,
                commit,
                item,
                received,
                digest,
                at,
                HeldState.RELEASED,
                null,
                null,
                unsigned,
                by,
                judged,
                edited,
                compared,
                protection);
    }

    /**
     * Returns this item in a state in which it goes nowhere any more, keeping an incoming one's
     * rule and dropping what an earlier release left on an outgoing one: its releaser and the
     * reason it did not arrive.
     *
     * @param next The state: refused, passed, dismissed or lapsed.
     * @return The same item, now in that state.
     */
    public Held withdrawn(final HeldState next) {
        return new Held(
                id,
                direction,
                task,
                run,
                place,
                commit,
                item,
                received,
                digest,
                at,
                next,
                direction == Direction.INCOMING ? reason : null,
                null,
                unsigned,
                null,
                null,
                edited,
                compared,
                protection);
    }

    /**
     * Returns this item as the owner account changed its text, keeping everything else, its mark
     * included.
     *
     * @param changed The item with its new text.
     * @param changedDigest The digest of its canonical content.
     * @return The changed item, marked edited.
     * @throws IllegalArgumentException For an incoming item or a resolve, which are never edited.
     */
    public Held changedTo(final ReviewItem changed, final String changedDigest) {
        return new Held(
                id,
                direction,
                task,
                run,
                place,
                commit,
                changed,
                received,
                changedDigest,
                at,
                state,
                reason,
                retryAt,
                unsigned,
                releasedBy,
                ruleProject,
                true,
                compared,
                protection);
    }
}
