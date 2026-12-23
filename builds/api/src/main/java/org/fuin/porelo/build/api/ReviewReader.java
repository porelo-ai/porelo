package org.fuin.porelo.build.api;

import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * What a forge adapter implements beside {@link BuildReader} to serve the review service: a pull
 * request's facts, the open one from a branch, its conversation, and the optional functions that
 * open one, write to it, resolve a thread, approve, merge, list a repository's pull requests, close
 * one and fork a repository.
 *
 * <p>A reader that also implements this is served by {@link BuildMain#run} on the same socket over
 * {@link ReviewProtocol}; one that does not serves the build service alone. Its {@link
 * BuildReader#describe()} names the functions it serves; an optional one it leaves out keeps its
 * default, which answers {@link FunctionNotSupported}, and the server answers a call to it without
 * calling. It reaches no verdict of its own, and nothing of its forge's format crosses: a
 * conversation and a submission are review profile 2 documents. Each method throws {@link
 * ForgeReviewRefused} when the forge would not answer; anything else it throws is answered as the
 * interface's {@code Failed}, so its message never holds the token.
 */
public interface ReviewReader {
    /** Returns the account the lent token acts as, when this adapter serves account. */
    default ReviewAccount account(final ForgeAccess access) {
        throw new FunctionNotSupported("account");
    }

    /**
     * Answers how the instance grants a token to a person's sign-in; function {@code sign-in}. It
     * is asked before any token exists, so it is lent none.
     *
     * @param api The instance's address as the credential names it, such as {@code
     *     https://forge.example/}; never empty.
     * @param clientId The client id the person's settings name for this instance, or {@code null}
     *     where they name none. An adapter that ships a client of its own for a forge gives that
     *     one; any other answers the one it was given, and none when it was given none.
     * @return How the instance grants a token.
     * @throws ForgeReviewRefused When the forge would not answer.
     */
    default SignInGrant signIn(final String api, final @Nullable String clientId) {
        throw new FunctionNotSupported("sign-in");
    }

    /**
     * Returns a pull request's facts.
     *
     * @param access The forge's API and the token lent for this call.
     * @param url The pull request's https address.
     * @return Its facts now.
     * @throws ForgeReviewRefused When the forge would not answer.
     */
    ReviewFacts pullRequest(ForgeAccess access, String url);

    /**
     * Returns the open pull request from a branch, opening none.
     *
     * @param access The forge's API and the token lent for this call.
     * @param upstream The repository as the project file names it.
     * @param branch The branch's name, not a ref.
     * @param from The owner of the repository the branch lies in, matched together with the branch,
     *     never the branch alone; {@code null} for upstream itself.
     * @return It, by its https address and its number; {@code null} when none is open from it.
     * @throws ForgeReviewRefused When the forge would not answer.
     */
    @Nullable FoundPullRequest pullRequestOf(
            ForgeAccess access, String upstream, String branch, @Nullable String from);

    /**
     * Returns one page of a pull request's whole conversation.
     *
     * @param access The forge's API and the token lent for this call.
     * @param url The pull request's https address.
     * @param cursor Where the page starts, as the previous page said; {@code null} for the first.
     * @return One profile 2 document of kind {@code page} stating its completeness, at most {@link
     *     ReviewProtocol#MOST_PAGE_RESULTS} results, and where the next page starts.
     * @throws ForgeReviewRefused When the forge would not answer, or holds what profile 2 cannot
     *     carry.
     */
    ConversationPage comments(ForgeAccess access, String url, @Nullable String cursor);

    /**
     * Writes one released result, once: function {@code thread-open} for a new thread, {@code
     * comment} for an answer in a thread, as {@code opens} says. The server calls it only for the
     * function the adapter's describe names; an adapter serving only one of them answers the other
     * with {@code NotSupported}, writing nothing.
     *
     * @param access The forge's API and the write token lent for this call.
     * @param url The pull request's https address.
     * @param document One profile 2 submission of exactly one result.
     * @param opens Whether it opens a new thread (function {@code thread-open}) or answers one
     *     (function {@code comment}).
     * @return The thread answered, or the new thread root's id: the forge's native id in decimal.
     * @throws ForgeReviewRefused When the forge would not write it, or {@link
     *     ForgeReviewRefused.Reason#WRITE_OUTCOME_UNKNOWN} when it was sent and no answer says
     *     whether it was written.
     */
    default String post(
            final ForgeAccess access,
            final String url,
            final String document,
            final boolean opens) {
        throw new FunctionNotSupported(opens ? "thread-open" : "comment");
    }

    /**
     * Opens a pull request from a branch into the repository's default branch, or answers the one
     * already open from that owner's branch, matched by owner and branch together, so asking twice
     * opens one; function {@code open}.
     *
     * @param access The forge's API and the token lent for this call; it must be allowed to open
     *     one.
     * @param upstream The repository as the project file names it.
     * @param branch The branch's name, such as {@code porelo/fix-login}.
     * @param title Its title, or {@code null} for the subject of the branch's newest commit.
     * @param from The owner of the fork the branch lies in; {@code null} for upstream itself.
     * @param body Its description, or {@code null} for none; UTF-8 of at most {@link
     *     ReviewProtocol#MOST_PAGE_BYTES} bytes, as a post's document.
     * @return The pull request.
     * @throws ForgeReviewRefused When the forge would not answer or not open it.
     */
    default PullRequest open(
            final ForgeAccess access,
            final String upstream,
            final String branch,
            final @Nullable String title,
            final @Nullable String from,
            final @Nullable String body) {
        throw new FunctionNotSupported("open");
    }

    /**
     * Approves a pull request at its head, as the account the token stands for; function {@code
     * approve}. An approval already given at that head is done.
     *
     * @param access The forge's API and the token lent for this call.
     * @param url The pull request's https address.
     * @param head The full commit id approved.
     * @throws ForgeReviewRefused When the forge would not approve it; {@link
     *     ForgeReviewRefused.Reason#HEAD_MOVED} when the head is no longer that commit.
     */
    default void approve(final ForgeAccess access, final String url, final String head) {
        throw new FunctionNotSupported("approve");
    }

    /**
     * Merges a pull request at its head into its base, as the forge's default merge does; function
     * {@code merge}. One already merged at that head answers its merge commit.
     *
     * @param access The forge's API and the token lent for this call.
     * @param url The pull request's https address.
     * @param head The full commit id merged.
     * @return The commit the base points at after the merge.
     * @throws ForgeReviewRefused When the forge would not merge it; {@link
     *     ForgeReviewRefused.Reason#HEAD_MOVED} when the head is no longer that commit.
     */
    default String merge(final ForgeAccess access, final String url, final String head) {
        throw new FunctionNotSupported("merge");
    }

    /**
     * Marks one thread of a pull request resolved, as the account the token stands for; function
     * {@code thread-resolve}. A thread the forge already shows resolved is done, so a second call
     * for it changes nothing.
     *
     * @param access The forge's API and the write token lent for this call.
     * @param url The pull request's https address.
     * @param thread The thread's id, as {@link #comments} and {@link #post} give it.
     * @throws ForgeReviewRefused When the forge would not resolve it: {@link
     *     ForgeReviewRefused.Reason#NO_SUCH_THREAD} for a thread the pull request does not hold, or
     *     {@link ForgeReviewRefused.Reason#WRITE_OUTCOME_UNKNOWN} when it was sent and no answer
     *     says whether it was written.
     */
    default void resolve(final ForgeAccess access, final String url, final String thread) {
        throw new FunctionNotSupported("thread-resolve");
    }

    /**
     * Returns one page of a repository's pull requests in one state, newest first; function {@code
     * list}.
     *
     * @param access The forge's API and the token lent for this call.
     * @param upstream The repository as the project file names it.
     * @param state Which pull requests.
     * @param author The login whose pull requests to list; {@code null} for every author's.
     * @param cursor Where the page starts, as the previous page said; {@code null} for the first.
     * @return The page.
     * @throws ForgeReviewRefused When the forge would not answer.
     */
    default PullRequestPage pullRequests(
            final ForgeAccess access,
            final String upstream,
            final ReviewFacts.State state,
            final @Nullable String author,
            final @Nullable String cursor) {
        throw new FunctionNotSupported("list");
    }

    /**
     * Closes a pull request without merging it, posting the comment first as the token's account;
     * function {@code close}. One already closed or merged is done and gets no comment, and a call
     * made again posts no comment the account already posted there with the same text.
     *
     * @param access The forge's API and the token lent for this call.
     * @param url The pull request's https address.
     * @param comment What is said before it is closed, or {@code null} for nothing; UTF-8 of at
     *     most {@link ReviewProtocol#MOST_PAGE_BYTES} bytes, as a post's document.
     * @throws ForgeReviewRefused When the forge would not close it, or {@link
     *     ForgeReviewRefused.Reason#WRITE_OUTCOME_UNKNOWN} when it was sent and no answer says
     *     whether it was commented on or closed.
     */
    default void close(final ForgeAccess access, final String url, final @Nullable String comment) {
        throw new FunctionNotSupported("close");
    }

    /**
     * Forks a repository into the account the token stands for, or answers the fork already there;
     * function {@code fork}. A fork the forge answers before its contents are there is waited for
     * until its default branch reads.
     *
     * @param access The forge's API and the token lent for this call.
     * @param upstream The repository as the project file names it.
     * @return The fork's https address, and whether this call made it.
     * @throws ForgeReviewRefused When the forge would not fork it, or {@link
     *     ForgeReviewRefused.Reason#WRITE_OUTCOME_UNKNOWN} when it was sent and no answer says
     *     whether the fork was made.
     */
    default ForkedRepository fork(final ForgeAccess access, final String upstream) {
        throw new FunctionNotSupported("fork");
    }
}
