package org.fuin.porelo.app.gate;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.gate.review.ForgeAccount;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.Producer;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.fuin.porelo.gate.review.PushEnd;
import org.fuin.porelo.gate.review.ReviewNeed;
import org.fuin.porelo.gate.review.ReviewPlace;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.Task;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.gate.review.TaskRights;
import org.jspecify.annotations.Nullable;

/**
 * Decides what a task may do, from the parts its start recorded: every other part of Porelo asks
 * here and names no kind of workspace, account or right.
 *
 * <ul>
 *   <li>A task pushes, replies, opens a thread, resolves one and rejects exactly where its recorded
 *       rights hold the right.
 *   <li>A task that works on its own is pinned only to a head its own gate took; one that reads
 *       another task's work may be pinned to any head.
 *   <li>At a gate push every task's items are the task's own, shown as "task NAME", and no account
 *       is used. At a pull request they go out under the forge instance's account.
 * </ul>
 *
 * <p>No task approves. Answers name vault entries, never a credential.
 */
public final class RecordedTaskRights implements TaskRights {

    /** Why a task at a gate push is lent no entry: its items are written as the task itself. */
    private static final String NO_ACCOUNT_AT_GATE = "a gate push uses no forge account";

    private final Function<String, Path> states;

    private final Function<String, Path> records;

    private final Entries entries;

    private final Reviews reviews;

    private final Accounts accounts;

    private final Ends ends;

    private final Forwarded forwarded;

    /**
     * The vault entries a task's items may go out under, by name; never a credential.
     *
     * <p>A stand-in answers fixed names and which of them the vault holds.
     */
    public interface Entries {

        /**
         * Whether the vault holds an entry.
         *
         * @param need The complete review need and project credential choice.
         * @return False for one it does not hold, and when the vault cannot tell.
         */
        boolean held(ReviewNeed need) throws PlaceUnreadable;
    }

    /**
     * Finds the credential a task's items go out under at a pull request, by what the write needs.
     *
     * <p>A stand-in answers a fixed id.
     */
    @FunctionalInterface
    public interface Reviews {

        /**
         * Returns the id of the credential that answers the need {@code review: comment} at a pull
         * request's instance, held by the person.
         *
         * @param pullRequest The pull request the items go out at.
         * @return The credential's id.
         * @throws PlaceUnreadable As {@code UnknownForge} when no instance is named for it or two
         *     are, and as {@code MissingForgeToken} when no credential answers the need or two
         *     answer it equally; the message names the need.
         */
        ReviewNeed credentialFor(PullRequestRef pullRequest, ReviewPlace place, String function)
                throws PlaceUnreadable;
    }

    /** Names the forge account an entry's token belongs to, as the forge adapter answered it. */
    @FunctionalInterface
    public interface Accounts {

        /**
         * Returns the account an entry's token is at a pull request's forge.
         *
         * @param pullRequest The pull request the items go out at, whose forge is asked.
         * @param need The complete review need and project credential choice.
         * @return The account.
         * @throws PlaceUnreadable When the forge cannot be asked or does not say.
         */
        ForgeAccount of(PullRequestRef pullRequest, ReviewNeed need) throws PlaceUnreadable;
    }

    /** Reads where a task's last push stands at its own gate, as the gate kept it. */
    @FunctionalInterface
    public interface Ends {

        /**
         * Returns the task's kept push end.
         *
         * @param task The task's name.
         * @return It, or empty when its gate took no push of it.
         * @throws IOException When the record cannot be read.
         */
        Optional<PushEnd> of(String task) throws IOException;
    }

    /**
     * Reads what a task's gate last forwarded to one branch of an upstream, as the gate kept it.
     */
    @FunctionalInterface
    public interface Forwarded {

        /** Answers nothing: no run at a pull request is pinned. */
        Forwarded NONE = (task, upstream, branch) -> Optional.empty();

        /**
         * Returns the last commit the task's gate forwarded there.
         *
         * @param task The task's name.
         * @param upstream The upstream repository, as the project names it.
         * @param branch The upstream branch.
         * @return The commit in full, or empty when the gate forwarded nothing of the task there.
         * @throws IOException When the record cannot be read.
         */
        Optional<String> of(String task, String upstream, String branch) throws IOException;
    }

    /**
     * Constructor without the gates' forwarded record: a task is pinned at no pull request of its
     * own.
     *
     * @param states A task's state directory, by the task's name, where its parts are kept.
     * @param entries The vault entries a task's items may go out under.
     * @param reviews Which credential a write at a pull request needs.
     * @param accounts The forge account an entry's token is.
     * @param ends Where a task's last push stands at its gate.
     */
    public RecordedTaskRights(
            final Function<String, Path> states,
            final Entries entries,
            final Reviews reviews,
            final Accounts accounts,
            final Ends ends) {
        this(states, task -> states.apply(task), entries, reviews, accounts, ends, Forwarded.NONE);
    }

    /**
     * Constructor.
     *
     * @param states A task's state directory, by the task's name, where its parts are kept.
     * @param records A task's durable record, by the task's name, which holds its parts while its
     *     state directory is gone, as after a reboot.
     * @param entries The vault entries a task's items may go out under.
     * @param reviews Which credential a write at a pull request needs.
     * @param accounts The forge account an entry's token is.
     * @param ends Where a task's last push stands at its gate.
     * @param forwarded What a task's gate last forwarded to an upstream branch.
     */
    public RecordedTaskRights(
            final Function<String, Path> states,
            final Function<String, Path> records,
            final Entries entries,
            final Reviews reviews,
            final Accounts accounts,
            final Ends ends,
            final Forwarded forwarded) {
        this.forwarded = Objects.requireNonNull(forwarded, "forwarded");
        this.states = Objects.requireNonNull(states, "states");
        this.records = Objects.requireNonNull(records, "records");
        this.entries = Objects.requireNonNull(entries, "entries");
        this.reviews = Objects.requireNonNull(reviews, "reviews");
        this.accounts = Objects.requireNonNull(accounts, "accounts");
        this.ends = Objects.requireNonNull(ends, "ends");
    }

    /**
     * {@inheritDoc}
     *
     * <p>Read from the task's state, and from its durable record while the state holds none. A task
     * with no record, or one that does not read, is refused every answer: it is never taken for one
     * that works on its own.
     *
     * @throws IllegalStateException When the task recorded no parts, or they do not read.
     */
    @Override
    public TaskParts parts(final String task) {
        final TaskParts inState = RunPlace.partsIn(states.apply(task));
        final TaskParts recorded =
                inState != null ? inState : RunPlace.partsIn(records.apply(task));
        if (recorded == null) {
            throw new IllegalStateException(
                    "task " + task + " recorded no parts; it is given no right");
        }
        return recorded;
    }

    @Override
    public boolean mayPush(final String task) {
        return parts(task).holds(Right.PUSH);
    }

    @Override
    public Producer postingAccount(final String task, final ReviewPlace place) {
        final Posting posting;
        try {
            if (pullRequest(place) == null) {
                // At a gate push every task's items go into Porelo's review journal as its own.
                return new Task(task);
            }
            posting = posting(task, place, "read", null);
            final PullRequestRef ref =
                    Objects.requireNonNull(
                            posting.ref(), "only a task at a gate push posts with no pull request");
            return accounts.of(ref, posting.need());
        } catch (PlaceUnreadable ex) {
            throw new IllegalStateException(ex.getMessage(), ex);
        }
    }

    @Override
    public ReviewNeed postingNeed(
            final String task,
            final ReviewPlace place,
            final String function,
            final @Nullable String account)
            throws PlaceUnreadable {
        final String login;
        if (account == null) {
            final Posting reading = posting(task, place, "read", null);
            final PullRequestRef ref =
                    Objects.requireNonNull(
                            reading.ref(), "a review credential names a pull request");
            login = accounts.of(ref, reading.need()).name();
        } else {
            login = account;
        }
        return posting(task, place, function, login).need();
    }

    @Override
    public boolean mayOpenThread(final String task, final ReviewPlace place) {
        return parts(task).holds(Right.OPEN_THREADS);
    }

    @Override
    public boolean mayReply(final String task, final ReviewPlace place) {
        return parts(task).holds(Right.REPLY);
    }

    @Override
    public boolean mayResolve(final String task, final ReviewPlace place) {
        return parts(task).holds(Right.RESOLVE_THREADS);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Only a task that reads another task's work, at a push waiting at the gate: a reject has no
     * other place, whatever a record planted beside the task holds.
     */
    @Override
    public boolean mayReject(final String task, final ReviewPlace place) {
        final TaskParts parts = parts(task);
        return parts.holds(Right.REJECT)
                && parts.readsAnothersWork()
                && place instanceof WaitingPushPlace;
    }

    /**
     * {@inheritDoc}
     *
     * <p>A task that reads another task's work may be pinned to any head. One that works on its own
     * only to a head its own gate took, as the gate kept its last push: waiting, approved or
     * rejected alike, since a task whose push was rejected still answers that head's threads. A
     * record that cannot be read pins nothing.
     */
    @Override
    public boolean mayPin(final String task, final String head) {
        return parts(task).readsAnothersWork() || tookAtGate(task, head);
    }

    /**
     * Whether a run at a pull request may be pinned to a head: a task that reads another task's
     * work to any, one that works on its own only to the commit its own gate last forwarded to that
     * upstream branch, which is what the pull request shows of its work. A record that cannot be
     * read pins nothing.
     *
     * @param task The task's name.
     * @param upstream The upstream repository the pull request is at, as the project names it.
     * @param branch The upstream branch the pull request is open from.
     * @param head The pull request's head, to be pinned.
     * @return True when it may be pinned there.
     * @throws RunPlaceCheck.Refused As {@code NotTheTasksPush} with the head, when it may not.
     */
    public boolean mayPinAtPullRequest(
            final String task, final String upstream, final String branch, final String head) {
        if (parts(task).readsAnothersWork()) {
            return true;
        }
        Optional<String> passed;
        try {
            passed = forwarded.of(task, upstream, branch);
        } catch (IOException ex) {
            passed = Optional.empty();
        }
        if (passed.filter(head::equals).isPresent()) {
            return true;
        }
        throw new RunPlaceCheck.Refused(
                RunPlaceCheck.Refusal.unavailable(
                        "NotTheTasksPush",
                        Map.of("head", head),
                        "the pull request's head is not what this task's gate passed on to "
                                + branch));
    }

    /** Names no entry, credential or token. */
    @Override
    public String toString() {
        return "RecordedTaskRights";
    }

    /**
     * The entry and place a task's items go out under, which both posting answers read, so they
     * cannot disagree.
     *
     * @param ref The pull request, or null for a gate push.
     * @param entry The vault entry, which the vault holds.
     */
    private record Posting(@Nullable PullRequestRef ref, ReviewNeed need) {}

    private Posting posting(
            final String task,
            final ReviewPlace place,
            final String function,
            final @Nullable String account)
            throws PlaceUnreadable {
        final PullRequestRef ref = pullRequest(place);
        if (ref == null) {
            throw new PlaceUnreadable(
                    PlaceUnreadable.Reason.FORGE_ADAPTER_MISSING, NO_ACCOUNT_AT_GATE);
        }
        // A task whose record does not read is refused here too, as for every other answer.
        parts(task);
        final ReviewNeed need = reviews.credentialFor(ref, place, function).asAccount(account);
        if (!entries.held(need)) {
            throw new PlaceUnreadable(
                    PlaceUnreadable.Reason.MISSING_FORGE_TOKEN,
                    "no secret answers "
                            + need.need().words()
                            + (need.credential() == null ? "" : " (" + need.credential() + ")"));
        }
        return new Posting(ref, need);
    }

    private boolean tookAtGate(final String task, final String head) {
        try {
            return ends.of(task).map(PushEnd::commit).filter(head::equals).isPresent();
        } catch (IOException ex) {
            // A record that cannot be read shows no head the gate took; nothing is pinned.
            return false;
        }
    }

    /**
     * Returns the pull request a place is, or null for a gate push, by the place's name as {@link
     * ReviewPlace#name()} gives it: a pull request's https address, or its plain http one on this
     * machine's forge, a gate push's project, repository and name. A name in the https or http
     * scheme, in any case, that is no pull request's address is refused.
     */
    private static @Nullable PullRequestRef pullRequest(final ReviewPlace place)
            throws PlaceUnreadable {
        final String name = place.name();
        if (!org.fuin.porelo.build.api.ReviewAddress.isWeb(name)) {
            return null;
        }
        try {
            return PullRequestRef.of(new URI(name));
        } catch (URISyntaxException | IllegalArgumentException ex) {
            throw new PlaceUnreadable(
                    PlaceUnreadable.Reason.UNKNOWN_FORGE,
                    "the place's name is no pull request's https address with a host");
        }
    }
}
