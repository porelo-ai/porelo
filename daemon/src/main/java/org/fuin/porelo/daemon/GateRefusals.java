package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;

import java.util.Map;
import org.fuin.porelo.gate.review.ReviewError;
import org.fuin.porelo.wire.varlink.VarlinkException;

/**
 * The errors the gate's methods answer with, each spelled in one place from what the gate's code
 * refused.
 */
final class GateRefusals {

    private GateRefusals() {}

    /**
     * Returns the contract's MovedSinceReview, the one spelling of it in the daemon.
     *
     * @param name The push.
     * @param reviewed The commit the caller reviewed, or "" when unknown.
     * @param now The commit the push waits at now, or "" when unknown.
     * @return The error.
     */
    static VarlinkException moved(final String name, final String reviewed, final String now) {
        return new VarlinkException(
                INTERFACE + "." + ReviewError.MOVED_SINCE_REVIEW.wireName(),
                Map.of("name", name, "reviewed", reviewed, "now", now));
    }

    /**
     * An approval that names no commit.
     *
     * @param name The push.
     * @param waiting The commit that waits now and could be forwarded.
     * @return {@code CommitNotNamed}.
     */
    static VarlinkException commitNotNamed(final String name, final String waiting) {
        return new VarlinkException(
                INTERFACE + ".CommitNotNamed", Map.of("name", name, "waiting", waiting));
    }

    /**
     * A push the forge or the upstream refused, with what it said.
     *
     * @param ex The refusal.
     * @return {@code PushRefused} with its details.
     */
    static VarlinkException pushRefused(final org.fuin.porelo.app.model.PushRefused ex) {
        return new VarlinkException(INTERFACE + ".PushRefused", ex.details());
    }

    /**
     * A branch that holds work the approved commit did not grow from.
     *
     * @param ex The refusal.
     * @return {@code BranchExists} naming the branch and its head.
     */
    static VarlinkException branchExists(final org.fuin.porelo.gate.GateException.BranchExists ex) {
        return new VarlinkException(
                INTERFACE + ".BranchExists", Map.of("branch", ex.branch(), "at", ex.at()));
    }

    /**
     * A branch the project's pattern does not accept.
     *
     * @param ex The refusal.
     * @return {@code BranchRefused} naming the branch and the pattern.
     */
    static VarlinkException branchRefused(
            final org.fuin.porelo.app.model.ApprovalBranch.Refused ex) {
        return new VarlinkException(
                INTERFACE + ".BranchRefused",
                Map.of("branch", ex.branch(), "pattern", ex.pattern()));
    }

    /**
     * A push whose branch is neither named nor known.
     *
     * @param name The push.
     * @return {@code BranchRequired} naming it.
     */
    static VarlinkException branchRequired(final String name) {
        return new VarlinkException(INTERFACE + ".BranchRequired", Map.of("name", name));
    }

    /**
     * A rejection of work the upstream already holds, without force.
     *
     * @param name The push.
     * @return {@code AlreadyUpstream} naming it.
     */
    static VarlinkException alreadyUpstream(final String name) {
        return new VarlinkException(INTERFACE + ".AlreadyUpstream", Map.of("name", name));
    }

    /**
     * A bundle larger than a reply may be.
     *
     * @param bytes What it would take.
     * @return {@code BundleTooLarge} with its size and the limit.
     */
    static VarlinkException bundleTooLarge(final long bytes) {
        return new VarlinkException(
                INTERFACE + ".BundleTooLarge",
                Map.of("bytes", bytes, "limit", org.fuin.porelo.gate.GitGate.BUNDLE_LIMIT));
    }

    /**
     * A refusal said in the gate's own words.
     *
     * @param message The words.
     * @return {@code Failed} with them.
     */
    static VarlinkException failed(final String message) {
        return new VarlinkException(INTERFACE + ".Failed", Map.of("message", message));
    }
}
