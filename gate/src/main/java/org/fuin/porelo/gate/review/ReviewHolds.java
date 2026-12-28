package org.fuin.porelo.gate.review;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The items held for the owner account's decision, both ways, for every task of the machine.
 * Nothing held reaches its place or its run before it is decided; an outgoing item that waits for
 * nobody is kept released by the holding rule and was never held undecided.
 *
 * <p>A stand-in keeps them in memory.
 */
public interface ReviewHolds {

    /**
     * Begins a run of a task at a place: every undecided item of its earlier runs there lapses.
     *
     * @param task The task's name.
     * @param place The place's name.
     * @return The new run's number there, from 1.
     */
    int startRun(String task, String place);

    /**
     * Holds an item of a run, undecided, with a new id and the digest of its canonical content. An
     * item of a run its task has already started again at the place is held lapsed, never
     * undecided.
     *
     * <p>The digest is the one {@code HoldJournal.digest} computes and documents: SHA-256 of the
     * item's fields, each as its UTF-8 length, a colon, its bytes and a line feed. A client never
     * computes it; it names the digest it was shown.
     *
     * @param run The run it belongs to.
     * @param task The task's name.
     * @param direction Outgoing from the run, or incoming to it.
     * @param item The item.
     * @param received For an incoming item what its place gave (id, thread, producer, time); null
     *     for an outgoing one.
     * @param rule For an incoming item the rule it was withheld by, the comment gate's filter rule
     *     id, kept as {@link Held#reason()}; null for an outgoing one.
     * @return The item as held, undecided or lapsed.
     * @throws IllegalArgumentException When an incoming item lacks what its place gave or its rule,
     *     or an outgoing one carries either.
     */
    Held hold(
            Run run,
            String task,
            Direction direction,
            ReviewItem item,
            @Nullable Kept received,
            @Nullable String rule);

    /**
     * Holds an item of a run as {@link #hold(Run, String, Direction, ReviewItem, Kept, String)}
     * does, marked unsigned when no certified key signed the message it came in.
     *
     * <p>A store that keeps no mark refuses an unsigned item rather than hold it unmarked.
     *
     * @param run The run it belongs to.
     * @param task The task's name.
     * @param direction Outgoing from the run, or incoming to it.
     * @param item The item.
     * @param received For an incoming item what its place gave; null for an outgoing one.
     * @param rule For an incoming item the rule it was withheld by; null for an outgoing one.
     * @param unsigned Whether no certified key signed it; only an outgoing item is.
     * @return The item as held, undecided or lapsed, with its mark.
     * @throws IllegalArgumentException As the other form does, and for an incoming item marked
     *     unsigned.
     * @throws UnsupportedOperationException When the item is unsigned and this store keeps no mark.
     */
    default Held hold(
            final Run run,
            final String task,
            final Direction direction,
            final ReviewItem item,
            final @Nullable Kept received,
            final @Nullable String rule,
            final boolean unsigned) {
        if (unsigned) {
            throw new UnsupportedOperationException("this store keeps no item marked unsigned");
        }
        return hold(run, task, direction, item, received, rule);
    }

    /**
     * Journals an outgoing item of a run that waits for nobody as released by the holding rule, in
     * one step: it is never undecided, so the owner account never sees it waiting nor decides it.
     * An item of a run its task has already started again at the place is not kept and comes back
     * lapsed.
     *
     * <p>A store that cannot journal it so refuses rather than hold it undecided.
     *
     * @param run The run it belongs to.
     * @param task The task's name.
     * @param item The item, signed by a certified key.
     * @return The item, released by {@link Releaser#RULE}, or lapsed.
     * @throws UnsupportedOperationException When this store keeps no item released by the rule.
     */
    default Held holdReleased(final Run run, final String task, final ReviewItem item) {
        throw new UnsupportedOperationException("this store keeps no item released by the rule");
    }

    /**
     * Finds the hold of an incoming item at a place by the item's id there, in any state, so a
     * comment read again in a later run keeps its decision.
     *
     * @param task The task's name.
     * @param place The place's name.
     * @param received The item's id at its place ({@link Kept#guid()}).
     * @return Its newest hold for that task and place, or empty.
     */
    Optional<Held> incoming(String task, String place, String received);

    /**
     * Lists the items that await the owner account: undecided ones, and released ones that did not
     * arrive, as {@link HeldState#awaitsOwner()} says.
     *
     * @param task A task's name, or null for every task of the machine.
     * @return Them, oldest first.
     */
    List<Held> undecided(@Nullable String task);

    /**
     * The undecided items of every task whose journal can be read, and what cannot be read.
     *
     * @param items The items, oldest first; a tie in time keeps the tasks in name order and each
     *     task's items in the order they were held.
     * @param unreadable The store's entries whose journal cannot be read, or that are no task's, by
     *     name and in name order.
     */
    record Undecided(List<Held> items, List<String> unreadable) {

        /** Keeps both lists as given, unchangeable. */
        public Undecided {
            items = List.copyOf(items);
            unreadable = List.copyOf(unreadable);
        }
    }

    /**
     * Lists the undecided items of every task of the machine, past a task whose journal cannot be
     * read: one damaged journal never hides every other task's items.
     *
     * @return The items, and the entries that could not be read.
     */
    default Undecided everyUndecided() {
        return new Undecided(undecided(null), List.of());
    }

    /**
     * Finds a held item by its id, in any state.
     *
     * @param task The task's name.
     * @param id The item's id.
     * @return It, or empty.
     */
    Optional<Held> find(String task, String id);

    /**
     * Decides one item, if its content is still the one shown, as the owner account: a released
     * item is released by {@link Releaser#OWNER} where the store keeps who released it. One its
     * place refused is decided anew; one that may have gone out is only refused, never released
     * again.
     *
     * @param task The task's name.
     * @param id The item's id.
     * @param digest The digest the decider was shown.
     * @param decision Release or refuse for an outgoing item, pass or dismiss for an incoming one.
     * @return The item in its new state.
     * @throws HoldRefused When no such item, the digest changed, it was decided, or it lapsed.
     * @throws IllegalArgumentException When the decision is not one for the item's direction.
     */
    Held decide(String task, String id, String digest, Decision decision) throws HoldRefused;

    /**
     * Changes the text of one undecided outgoing comment or reply, if its content is still the one
     * shown, as the owner account. Its path, side, lines, thread and suggestion stay, and so does a
     * mark unsigned. The changed item has a new digest, so a decision naming the earlier one is
     * refused. The text the item already has changes nothing and marks nothing.
     *
     * @param task The task's name.
     * @param id The item's id.
     * @param digest The digest the person was shown.
     * @param text The new text, judged by the same rules as a producer's.
     * @return The item as it is held now, marked edited once its text was changed.
     * @throws HoldRefused When no such item, the digest changed, it was decided, or it lapsed.
     * @throws ReviewRefused When the text breaks a rule or a limit, by its name and never the text.
     * @throws IllegalArgumentException For an incoming item, or a resolve, which has no text.
     * @throws UnsupportedOperationException When this store changes no held item.
     */
    default Held edit(final String task, final String id, final String digest, final Body text)
            throws HoldRefused, ReviewRefused {
        throw new UnsupportedOperationException("this store changes no held item");
    }

    /**
     * Lists the outgoing items due for a write: released ones, and retried ones whose time passed.
     *
     * @param now The time it is.
     * @return Them, oldest first.
     */
    List<Held> due(Instant now);

    /**
     * Lists the items handed to their place's write whose answer was never marked. Asked where no
     * write is under way, each was left so by a crash or by a mark that failed.
     *
     * @return Them, oldest first.
     */
    default List<Held> unanswered() {
        return List.of();
    }

    /**
     * Records that a due item is handed to its place's write now, before the write, so an item
     * whose answer is never marked is not written again by itself.
     *
     * @param task The task's name.
     * @param id The item's id.
     * @return The item, now {@link HeldState#SENDING}.
     * @throws IllegalStateException When the task holds no such item, or it is not released or
     *     waiting for a retry whose time passed.
     */
    Held sending(String task, String id);

    /**
     * Marks what became of an item's write: delivered, not delivered with the place's reason,
     * retried after the time a rate limit named (rounded up to a whole second), or of unknown
     * outcome, never retried. An item being sent takes any answer; a released or retried one that
     * was never handed to its place's write only a refusal.
     *
     * @param task The task's name.
     * @param id The item's id.
     * @param outcome What the place answered.
     * @param now The time it is, from which a rate limit's wait is counted.
     * @throws IllegalStateException When the task holds no such item, or its state takes no such
     *     answer.
     */
    void mark(String task, String id, WriteOutcome outcome, Instant now);

    /**
     * Counts the items of a task that await the owner account, as its row shows them.
     *
     * @param task The task's name.
     * @return How many.
     */
    int count(String task);

    /**
     * Says whether nothing of a task is left to decide or to send: no item of it is undecided,
     * released, being sent, waits to be written again, whenever that is due, or did not arrive.
     *
     * @param task The task's name.
     * @return True when none is, and for a task that never held one.
     * @throws java.io.UncheckedIOException When its items cannot be read, which says nothing of
     *     them.
     * @throws UnsupportedOperationException When this store does not say.
     */
    default boolean settled(final String task) {
        throw new UnsupportedOperationException(
                "this store does not say whether a task is settled");
    }
}
