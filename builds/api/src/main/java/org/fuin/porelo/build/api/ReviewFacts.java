package org.fuin.porelo.build.api;

import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * A pull request as its forge answered it at one moment.
 *
 * @param repository The address of the repository its head is read from: https, or plain http on
 *     this machine's forge as {@link ReviewAddress} takes it.
 * @param head The commit reviewed: the pull request's head, for a merged one the head that merged.
 * @param base The base branch's commit.
 * @param mergeBase The merge base of head and base.
 * @param state Open, merged or closed.
 * @param approved The forge's observed verdict at the head, read only.
 * @param mergeCommit The merge commit exactly when merged, else {@code null}.
 * @param mergedHead The branch the merge commit went onto exactly when merged, else {@code null}.
 * @param decidedAt When the forge merged or closed it, exactly when merged or closed, else {@code
 *     null}.
 * @param account The forge account the token the facts were read with stands for, or {@code null}
 *     when the forge does not say.
 * @param opening Who opened it, from which branch of whose repository, into which branch and when;
 *     each field absent where the forge does not say.
 * @param number Its number at the forge; {@code null} where the adapter does not say.
 */
public record ReviewFacts(
        String repository,
        String head,
        String base,
        String mergeBase,
        State state,
        boolean approved,
        @Nullable String mergeCommit,
        @Nullable String mergedHead,
        @Nullable Instant decidedAt,
        @Nullable Account account,
        PullRequestOpening opening,
        @Nullable Long number) {

    private static final String COMMIT = "[0-9a-f]{40}|[0-9a-f]{64}";

    /**
     * An account at the forge, bounded as review profile 2 bounds a forge account's id and name.
     *
     * @param id The forge's id of the account, which a renamed account keeps.
     * @param login Its name as shown.
     */
    public record Account(String id, String login) {

        /** The most characters an account's id has, as profile 2 bounds it. */
        public static final int MOST_ID = 64;

        /** The most characters an account's login has, as profile 2 bounds its name. */
        public static final int MOST_LOGIN = 256;

        /** Refuses an id or a login that is blank, past its bound or holds a control character. */
        public Account {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(login, "login");
            if (!AdapterText.isPlain(id, MOST_ID)) {
                throw new IllegalArgumentException(
                        "the account's id is blank, past 64 characters or not plain");
            }
            if (!AdapterText.isPlain(login, MOST_LOGIN)) {
                throw new IllegalArgumentException(
                        "the account's login is blank, past 256 characters or not plain");
            }
        }
    }

    /** Where a pull request stands at its forge. */
    public enum State {
        /** Open: its head may still move. */
        OPEN,
        /** Merged: its head went onto its base. */
        MERGED,
        /** Closed without a merge. */
        CLOSED;

        /**
         * Returns the state's name on the wire.
         *
         * @return Lower case.
         */
        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * Refuses a repository that is no review address of profile 2's shape, a commit not written in
     * full, a merged branch git would not accept, and a merge commit or branch on a pull request
     * that is not merged, or missing on one that is, and a decision time on a pull request that is
     * open, or missing on one merged or closed, and a number that is not positive.
     */
    public ReviewFacts {
        Objects.requireNonNull(repository, "repository");
        Objects.requireNonNull(head, "head");
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(mergeBase, "mergeBase");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(opening, "opening");
        Answers.number(number);
        if (!ReviewAddress.isRepository(repository)) {
            throw new IllegalArgumentException(
                    "the repository's address is https://<host>[:<port>] and 2 to 8 segments");
        }
        for (final String commit : new String[] {head, base, mergeBase}) {
            if (!commit.matches(COMMIT)) {
                throw new IllegalArgumentException("a commit is not a full commit id");
            }
        }
        final boolean merged = state == State.MERGED;
        if (merged != (mergeCommit != null) || merged != (mergedHead != null)) {
            throw new IllegalArgumentException(
                    "a merge commit and its branch are given exactly when merged");
        }
        if ((state == State.OPEN) != (decidedAt == null)) {
            throw new IllegalArgumentException(
                    "decidedAt is given exactly when the pull request is merged or closed");
        }
        if (mergeCommit != null && !mergeCommit.matches(COMMIT)) {
            throw new IllegalArgumentException("the merge commit is not a full commit id");
        }
        if (mergedHead != null && !AdapterText.isBranch(mergedHead)) {
            throw new IllegalArgumentException("the merged branch is no branch name git accepts");
        }
    }
}
