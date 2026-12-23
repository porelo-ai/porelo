package org.fuin.porelo.gate;

import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;

/**
 * Makes the signed merge of reviewed work and hands out only one that carries a signature.
 *
 * <p>Whose key, whose name and which of git's configuration count is the caller's to say, by the
 * git it hands in: a person approving at a terminal merges in a checkout with their own git; a
 * merge that was shown before it is made is a commit of exactly the tree shown.
 */
final class SignedMerge {

    /** Runs one git command in the repository the merge is made in. */
    @FunctionalInterface
    interface Git {

        /**
         * Runs it.
         *
         * @param arguments What follows the repository's place.
         * @return How it ended, successfully.
         * @throws CommandException When it failed.
         */
        CommandResult run(String... arguments);
    }

    private final Git git;

    SignedMerge(final Git git) {
        this.git = git;
    }

    /** The message of a merge of the work waiting under a name. */
    static String message(final String name) {
        return "Merge " + name + ", reviewed and signed";
    }

    /**
     * Merges a commit onto the one checked out.
     *
     * @param name The work's name.
     * @param commit The commit to merge, as git takes one.
     * @return The merge's full commit.
     * @throws GateException When it was not made, or came out unsigned.
     */
    String inCheckout(final String name, final String commit) {
        final CommandResult merged;
        try {
            merged = git.run("merge", "--no-ff", "-S", "-m", message(name), commit);
        } catch (CommandException ex) {
            throw new GateException(
                    "The merge of '"
                            + name
                            + "' could not be made or signed: "
                            + ex.getMessage()
                            + ". Signing uses your own git: set user.signingkey (and gpg.format ssh"
                            + " for an ssh key) where you approve",
                    ex);
        }
        if (!signed("HEAD")) {
            throw new GateException(
                    "The merge of '"
                            + name
                            + "' came out unsigned, so it is not pushed; set"
                            + " user.signingkey where you approve ("
                            + merged.standardOutput().strip()
                            + ")");
        }
        return git.run("rev-parse", "HEAD").standardOutput().strip();
    }

    /**
     * Commits a tree as the merge of two commits.
     *
     * @param name The work's name.
     * @param tree The merge's tree.
     * @param base The first parent.
     * @param commit The second parent.
     * @return The merge's full commit.
     * @throws CommandException When git did not make it, its signer's words in the failure.
     * @throws GateException When it came out unsigned.
     */
    String ofTree(final String name, final String tree, final String base, final String commit) {
        final String merge =
                git.run("commit-tree", "-S", "-p", base, "-p", commit, "-m", message(name), tree)
                        .standardOutput()
                        .strip();
        if (!signed(merge)) {
            throw new GateException("The merge of '" + name + "' came out unsigned");
        }
        return merge;
    }

    /**
     * Whether a commit carries a signature at all - not whether this machine can verify it: '%G?'
     * answers "N" for an ssh signature whenever no allowed-signers file is configured, which is the
     * ordinary case where a person approves.
     */
    private boolean signed(final String commit) {
        return git.run("cat-file", "commit", commit)
                .standardOutput()
                .lines()
                .anyMatch(line -> line.startsWith("gpgsig "));
    }
}
