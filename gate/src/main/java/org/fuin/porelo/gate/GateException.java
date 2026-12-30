package org.fuin.porelo.gate;

/** A gate operation failed. */
public class GateException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Constructor with message.
     *
     * @param message What failed.
     */
    public GateException(String message) {
        super(message);
    }

    /**
     * Constructor with message and cause.
     *
     * @param message What failed.
     * @param cause Cause.
     */
    public GateException(String message, Throwable cause) {
        super(message, cause);
    }

    /**
     * Returns the exit code a command ends with for this failure.
     *
     * @return 70, unless the failure says otherwise.
     */
    public int exitCode() {
        return 70;
    }

    /**
     * The forge did not answer a push the gate passed on, or an approval forwarded, within its
     * limit, so the push was ended: not a refusal, since the forge said nothing.
     */
    public static final class ForgeSilent extends GateException {

        private static final long serialVersionUID = 1L;

        /** Who is told to try again, and so what they do: an agent pushes, a person approves. */
        public enum Again {
            /** An agent's push the gate passed on. */
            PUSH(" - push again", " - push again, which sets only this task's branch"),
            /** A person's approval the gate forwarded. */
            APPROVE(
                    " - approve again",
                    " - approve again, which sends the same reviewed commit to the same branch");

            private final String notHeld;
            private final String notKnown;

            Again(final String notHeld, final String notKnown) {
                this.notHeld = notHeld;
                this.notKnown = notKnown;
            }
        }

        /**
         * Constructor.
         *
         * <p>A push ended at its limit may still have reached the forge, which then stalled: the
         * gate asks after it, and says only what the answer bears out.
         *
         * @param limit How long the gate waited.
         * @param notHeld Whether the forge, asked after, did not hold the commit; {@code false}
         *     when that is not known either.
         * @param again Whose step it was, which the words tell them to take again.
         */
        public ForgeSilent(
                final java.time.Duration limit, final boolean notHeld, final Again again) {
            super(
                    "the forge did not answer within "
                            + limit.toSeconds()
                            + " s"
                            + (notHeld
                                    ? " and did not hold the push when asked after" + again.notHeld
                                    : "; whether it took the push is not known" + again.notKnown));
        }
    }

    /**
     * The branch of a pull request a task was to go on in is not at the head its forge answered.
     */
    public static final class PullRequestMoved extends GateException {

        private static final long serialVersionUID = 1L;

        /**
         * Constructor.
         *
         * @param branch The pull request's branch.
         * @param expected The head the forge answered.
         * @param at What the branch holds, or {@code null} when it is not there.
         */
        public PullRequestMoved(
                final String branch,
                final String expected,
                final @org.jspecify.annotations.Nullable String at) {
            super(
                    "the pull request's branch '"
                            + branch
                            + (at == null
                                    ? "' is not at the upstream"
                                    : "' holds " + at + " at the upstream")
                            + ", and its forge answered "
                            + expected);
        }
    }

    /**
     * A newer push arrived under a task's name while the gate forgot the task's ref, so the ref was
     * not deleted: the newer push stays at the gate, and nothing else of the task was forgotten.
     */
    public static final class NewerPush extends GateException {

        private static final long serialVersionUID = 1L;

        /**
         * Constructor.
         *
         * @param name The task's name.
         * @param commit The commit the newer push holds.
         */
        public NewerPush(final String name, final String commit) {
            super(
                    "a newer push arrived under '"
                            + name
                            + "' while the gate forgot it: "
                            + commit
                            + " stays at the gate, and nothing of the task was forgotten");
        }
    }

    /**
     * The checkout a mirror would be made from is a shallow clone: its mirror would be shallow for
     * good, and no task could fetch from it. No mirror was made.
     */
    public static final class ShallowSeed extends GateException {

        private static final long serialVersionUID = 1L;

        /**
         * Constructor.
         *
         * @param checkout The checkout.
         */
        public ShallowSeed(final String checkout) {
            super(
                    "the checkout "
                            + checkout
                            + " is a shallow clone, whose history is cut, and a task cannot start"
                            + " from it; run 'git fetch --unshallow' in it and start again");
        }
    }

    /**
     * A reject named the commit the person reviewed, and the push under its name is no longer that
     * commit: nothing was discarded, recorded or told, and what waits now waits for its own review.
     */
    public static final class NewerPushWaits extends GateException {

        private static final long serialVersionUID = 1L;

        /** The commit the person reviewed. */
        private final String reviewed;

        /** The commit that waits now, or {@code null} when nothing does. */
        private final @org.jspecify.annotations.Nullable String now;

        /**
         * Constructor.
         *
         * @param name The waiting work's name.
         * @param reviewed The commit the person reviewed.
         * @param now The commit that waits now, or {@code null} when nothing does.
         */
        public NewerPushWaits(
                final String name,
                final String reviewed,
                final @org.jspecify.annotations.Nullable String now) {
            super(
                    "'"
                            + name
                            + "' is no longer the commit that was reviewed: "
                            + reviewed
                            + " was read, "
                            + (now == null
                                    ? "nothing waits under it now"
                                    : now + " waits for its own review")
                            + ". Nothing was discarded");
            this.reviewed = reviewed;
            this.now = now;
        }

        /**
         * @return The commit the person reviewed.
         */
        public String reviewed() {
            return reviewed;
        }

        /**
         * @return The commit that waits now, or {@code null} when nothing does.
         */
        public @org.jspecify.annotations.Nullable String now() {
            return now;
        }
    }

    /**
     * What waits takes more to read than the gate gives one review: it was not shown, and it stays
     * waiting.
     */
    public static final class TooLargeToReview extends GateException {

        private static final long serialVersionUID = 1L;

        /** The commit that waits. */
        private final String commit;

        /** The limit. */
        private final long limit;

        /**
         * Constructor.
         *
         * @param commit The commit that waits.
         * @param limit The limit, in bytes.
         */
        public TooLargeToReview(final String commit, final long limit) {
            this(
                    "too large to review: reading "
                            + commit
                            + " takes more memory or time than one review is given. It stays"
                            + " waiting; 'porelo gate reject' discards it",
                    commit,
                    limit);
        }

        TooLargeToReview(final String message, final String commit, final long limit) {
            super(message);
            this.commit = commit;
            this.limit = limit;
        }

        /**
         * @return The commit that waits.
         */
        public String commit() {
            return commit;
        }

        /**
         * @return The limit, in bytes.
         */
        public long limit() {
            return limit;
        }
    }

    /**
     * A push moved after a person reviewed it, so nothing was forwarded: what goes is what was
     * read.
     */
    public static final class MovedSinceReview extends GateException {

        private static final long serialVersionUID = 1L;

        /** The commit the person reviewed. */
        private final String reviewed;

        /** The commit the push holds now. */
        private final String now;

        /**
         * Constructor.
         *
         * @param name The pending push.
         * @param reviewed The commit the person reviewed.
         * @param now The commit it holds now.
         */
        public MovedSinceReview(String name, String reviewed, String now) {
            super(
                    "'"
                            + name
                            + "' moved since it was reviewed: "
                            + reviewed
                            + " was read, it holds "
                            + now
                            + " now. Review it again; nothing was forwarded");
            this.reviewed = reviewed;
            this.now = now;
        }

        /**
         * @return The commit the person reviewed.
         */
        public String reviewed() {
            return reviewed;
        }

        /**
         * @return The commit the push holds now.
         */
        public String now() {
            return now;
        }
    }

    /**
     * The branch an approve would write is checked out in the checkout it goes into, or in one of
     * its worktrees. Nothing was written: git would leave the files there behind the branch.
     */
    public static final class BranchCheckedOut extends GateException {

        private static final long serialVersionUID = 1L;

        /** The branch. */
        private final String branch;

        /** Where it is checked out. */
        private final String checkout;

        /**
         * Constructor.
         *
         * @param branch The branch.
         * @param checkout The checkout or worktree it is checked out in.
         */
        public BranchCheckedOut(final String branch, final String checkout) {
            super(
                    branch
                            + " is checked out in "
                            + checkout
                            + "; switch to another branch first, nothing moved");
            this.branch = branch;
            this.checkout = checkout;
        }

        /**
         * @return The branch.
         */
        public String branch() {
            return branch;
        }

        /**
         * @return The checkout or worktree it is checked out in.
         */
        public String checkout() {
            return checkout;
        }
    }

    /**
     * The branch an approve would push to holds work the reviewed commit did not grow from -
     * earlier work of a task whose name came back. Nothing was pushed; another branch takes it,
     * never a force over the old one.
     */
    public static final class BranchExists extends GateException {

        private static final long serialVersionUID = 1L;

        /** The branch. */
        private final String branch;

        /** The commit it holds. */
        private final String at;

        /**
         * Constructor.
         *
         * @param branch The branch.
         * @param at The commit it holds.
         */
        public BranchExists(String branch, String at) {
            super(
                    branch
                            + " already holds "
                            + at
                            + ", from earlier work; nothing was pushed - approve onto another"
                            + " branch");
            this.branch = branch;
            this.at = at;
        }

        /**
         * @return The branch.
         */
        public String branch() {
            return branch;
        }

        /**
         * @return The commit it holds.
         */
        public String at() {
            return at;
        }
    }

    /**
     * The branch the work goes to holds a commit the work does not contain, and which the task may
     * not replace. Nothing was replaced; the work is brought up to date with it first.
     */
    public static final class BranchMoved extends GateException {

        private static final long serialVersionUID = 1L;

        private final String branch;

        private final String now;

        /**
         * Constructor.
         *
         * @param branch The branch.
         * @param now The commit it holds.
         * @param fetched The ref the task finds that commit under at its gate, or {@code null}.
         */
        public BranchMoved(
                final String branch,
                final String now,
                final @org.jspecify.annotations.Nullable String fetched) {
            super(
                    branch
                            + " moved at the upstream: it holds "
                            + now
                            + ", which this work does not contain; nothing was replaced - bring the"
                            + " work up to date with it first"
                            + (fetched == null
                                    ? " and push again"
                                    : ": 'git fetch porelo "
                                            + fetched
                                            + "' in the task, merge FETCH_HEAD and push again"));
            this.branch = branch;
            this.now = now;
        }

        /**
         * @return The branch.
         */
        public String branch() {
            return branch;
        }

        /**
         * @return The commit it holds.
         */
        public String now() {
            return now;
        }
    }
}
