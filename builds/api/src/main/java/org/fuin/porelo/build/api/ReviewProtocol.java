package org.fuin.porelo.build.api;

import org.fuin.porelo.contracts.adapter.review.Operation;

/**
 * The review contract between Porelo and a forge adapter, served beside {@link BuildProtocol} on
 * the adapter's one socket.
 *
 * <p>Versioned apart from the build contract, so a change to one never makes an adapter misread the
 * other: Porelo refuses an adapter whose review version it does not know.
 */
public final class ReviewProtocol {

    /** Returns the account the token acts as. */
    public static final String ACCOUNT = Operation.ACCOUNT.path();

    /** Answers how the instance grants a token to a sign-in. */
    public static final String SIGN_IN = Operation.SIGN_IN.path();

    /** Returns a pull request's facts. */
    public static final String PULL_REQUEST = Operation.PULL_REQUEST.path();

    /** Returns the open pull request from a branch, opening none. */
    public static final String PULL_REQUEST_OF = Operation.PULL_REQUEST_OF.path();

    /** Returns one page of a pull request's conversation. */
    public static final String COMMENTS = Operation.COMMENTS.path();

    /** Writes one released result. */
    public static final String POST = Operation.POST.path();

    /** Marks one thread of a pull request resolved. */
    public static final String RESOLVE = Operation.RESOLVE.path();

    /** Opens a pull request from a branch, or answers the open one. */
    public static final String OPEN_PULL_REQUEST = Operation.OPEN_PULL_REQUEST.path();

    /** Approves a pull request at its head. */
    public static final String APPROVE = Operation.APPROVE.path();

    /** Merges a pull request at its head. */
    public static final String MERGE = Operation.MERGE.path();

    /** Returns one page of a repository's pull requests in one state. */
    public static final String PULL_REQUESTS = Operation.PULL_REQUESTS.path();

    /** Closes a pull request without merging it. */
    public static final String CLOSE = Operation.CLOSE.path();

    /** Forks a repository into the token's account, or answers the fork already there. */
    public static final String FORK = Operation.FORK.path();

    /** The most bytes of one page's document. */
    public static final int MOST_PAGE_BYTES = 1024 * 1024;

    /** The most results one page holds. */
    public static final int MOST_PAGE_RESULTS = 100;

    private ReviewProtocol() {
        throw new UnsupportedOperationException("Constants");
    }
}
