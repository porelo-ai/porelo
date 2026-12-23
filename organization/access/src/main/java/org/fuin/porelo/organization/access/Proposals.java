package org.fuin.porelo.organization.access;

import java.io.IOException;
import java.util.List;
import org.fuin.porelo.organization.OrganizationWrites.Acting;
import org.jspecify.annotations.Nullable;

/** A person's own signed first card, waiting outside main until an admin accepts its commit. */
public interface Proposals {

    /** The forge's pull request; its commit is fetched from the organization's own pull ref. */
    record Pull(
            long number,
            String url,
            String author,
            String branch,
            String base,
            String commit,
            String opened,
            boolean open,
            boolean merged,
            String sourceOwner) {}

    /**
     * What the forge alone knows; the organization's adapter judges everything the proposal
     * carries.
     */
    interface Forge {
        /** Returns the authenticated forge login. */
        String login();

        /**
         * Lists open pull requests, including all pages; one that cannot be a person's proposal by
         * what the forge lists of it may be left out.
         */
        List<Pull> list();

        /**
         * Reads afresh a pull request this forge listed, opened or read: at its address, never
         * found again by its number.
         */
        Pull read(Pull pull);

        /**
         * Names the ref of the organization's repository the forge keeps a pull request's head at.
         */
        String pullRequestRef(long number);

        /** Forks into this login, waiting until git can read it, and returns its git address. */
        String fork(String login);

        /** Opens a pull request from the person's branch, in the organization or their fork. */
        Pull open(String login, boolean fork);

        /**
         * Closes a pull request this forge listed, opened or read, at its address, and leaves the
         * reason as a comment.
         */
        void close(Pull pull, String comment);
    }

    /** A command's state and its pull request URL, absent when the card was filed directly. */
    record Result(String state, @Nullable String pullRequest) {}

    /** A judged proposal, with a reason when it is stale or refused. */
    record Proposal(
            String login,
            String name,
            String fingerprint,
            Pull pullRequest,
            String state,
            String reason) {}

    /**
     * Returns proposals whose fetched tips must contain the revision already trusted here.
     *
     * @param revision The revision, or {@code null} when none is trusted yet.
     * @return Them.
     */
    Proposals standingAt(@Nullable String revision);

    /**
     * Files the kept card or proposes its own commit; withdrawing closes only this person's
     * proposal.
     *
     * @param acting Who acts.
     * @param text The card's text.
     * @param withdraw Whether the person's own proposal is closed instead.
     * @return The state and the pull request.
     * @throws IOException When it cannot be done.
     */
    Result join(Acting acting, String text, boolean withdraw) throws IOException;

    /**
     * Judges every own-branch, own-author proposal on a fresh main.
     *
     * @return Them.
     * @throws IOException When they cannot be read.
     */
    List<Proposal> proposals() throws IOException;

    /**
     * Checks the admin afresh, judges again, and takes the unchanged person's commit.
     *
     * @param acting The admin.
     * @param login The person.
     * @return The state and the pull request.
     * @throws IOException When it cannot be done.
     */
    Result accept(Acting acting, String login) throws IOException;

    /**
     * Checks the admin afresh before closing a person's proposal with a comment.
     *
     * @param acting The admin.
     * @param login The person.
     * @return The state and the pull request.
     * @throws IOException When it cannot be done.
     */
    Result decline(Acting acting, String login) throws IOException;
}
