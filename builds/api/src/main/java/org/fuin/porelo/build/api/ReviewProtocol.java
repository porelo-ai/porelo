package org.fuin.porelo.build.api;

import org.fuin.porelo.wire.adapter.FunctionNotSupported;

/**
 * The review contract between Porelo and a forge adapter, served beside {@link
 * BuildProtocol#INTERFACE} on the adapter's one socket.
 *
 * <p>Versioned apart from the build contract, so a change to one never makes an adapter misread the
 * other: Porelo refuses an adapter whose review version it does not know.
 */
public final class ReviewProtocol {

    /** Varlink interface both sides implement. */
    public static final String INTERFACE = ForgeContracts.REVIEW.varlinkInterface();

    /**
     * Version of this contract; raised when a change would make an older Porelo misread a newer
     * adapter, or the reverse.
     */
    public static final int VERSION = ForgeContracts.REVIEW.version();

    /** Returns the account the token acts as. */
    public static final String ACCOUNT = ForgeContracts.REVIEW.wireName("Account");

    /** Answers how the instance grants a token to a sign-in. */
    public static final String SIGN_IN = ForgeContracts.REVIEW.wireName("SignIn");

    /** Returns a pull request's facts. */
    public static final String PULL_REQUEST = ForgeContracts.REVIEW.wireName("PullRequest");

    /** Returns the open pull request from a branch, opening none. */
    public static final String PULL_REQUEST_OF = ForgeContracts.REVIEW.wireName("PullRequestOf");

    /** Returns one page of a pull request's conversation. */
    public static final String COMMENTS = ForgeContracts.REVIEW.wireName("Comments");

    /** Writes one released result. */
    public static final String POST = ForgeContracts.REVIEW.wireName("Post");

    /** Marks one thread of a pull request resolved. */
    public static final String RESOLVE = ForgeContracts.REVIEW.wireName("Resolve");

    /** Opens a pull request from a branch, or answers the open one. */
    public static final String OPEN_PULL_REQUEST =
            ForgeContracts.REVIEW.wireName("OpenPullRequest");

    /** Approves a pull request at its head. */
    public static final String APPROVE = ForgeContracts.REVIEW.wireName("Approve");

    /** Merges a pull request at its head. */
    public static final String MERGE = ForgeContracts.REVIEW.wireName("Merge");

    /** Returns one page of a repository's pull requests in one state. */
    public static final String PULL_REQUESTS = ForgeContracts.REVIEW.wireName("PullRequests");

    /** Closes a pull request without merging it. */
    public static final String CLOSE = ForgeContracts.REVIEW.wireName("Close");

    /** Forks a repository into the token's account, or answers the fork already there. */
    public static final String FORK = ForgeContracts.REVIEW.wireName("Fork");

    /** The error of a call needing a function the adapter does not serve. */
    public static final String NOT_SUPPORTED = INTERFACE + "." + FunctionNotSupported.ERROR;

    /** The most bytes of one page's document. */
    public static final int MOST_PAGE_BYTES = 1024 * 1024;

    /** The most results one page holds. */
    public static final int MOST_PAGE_RESULTS = 100;

    private ReviewProtocol() {
        throw new UnsupportedOperationException("Constants");
    }

    /**
     * Returns a refusal's fully qualified error name.
     *
     * @param reason One of {@link ForgeReviewRefused.Reason}.
     * @return The name on the wire.
     */
    static String error(final ForgeReviewRefused.Reason reason) {
        return INTERFACE + "." + reason.wire();
    }
}
