package org.fuin.porelo.organization.gittree;

import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.access.FetchAccess;

/**
 * Reads why git did not reach the organization's repository from what git wrote, keeping only git's
 * own lines and none of what the run was lent.
 */
final class GitFailures {

    private GitFailures() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Creates one from what git wrote on its standard error, keeping only git's own lines.
     *
     * @param lead What a person reads before git's words.
     * @param standardError What git wrote.
     * @return It.
     */
    static OrganizationUnreachable fromGit(final String lead, final String standardError) {
        return fromGit(lead, standardError, java.util.Set.of());
    }

    /**
     * Creates one from what git wrote on its standard error, first clearing every value lent to
     * that git run, then keeping only git's own lines.
     *
     * @param lead What a person reads before git's words.
     * @param standardError What git wrote.
     * @param lent What the run was lent, in each form it may be said, as {@link
     *     FetchAccess.Lease#lent()} names it.
     * @return It.
     */
    static OrganizationUnreachable fromGit(
            final String lead,
            final String standardError,
            final java.util.Collection<String> lent) {
        // What was lent goes first, by value: git quotes the forge in more shapes than any
        // filter of its lines knows. The filter stays as a second layer. User information is
        // left out before the words are cut: a cut through an address would leave its user and
        // secret without the '@' that marks them.
        final String own =
                org.fuin.porelo.vault.RegistryText.printable(
                        ForgeAddress.withoutUserinfoIn(
                                joinedWithout(TreeRepository.gitsOwnWords(standardError), lent)));
        if (own.isEmpty()) {
            return new OrganizationUnreachable(lead);
        }
        final String said = own.length() > SAID ? own.substring(0, SAID) : own;
        return new OrganizationUnreachable(lead + ": " + said, causeOf(said), said);
    }

    private static final int SAID = 400;

    /** Where Java names the folder a program could not be started in, a scratch folder here. */
    private static final java.util.regex.Pattern IN_FOLDER =
            java.util.regex.Pattern.compile(" \\(in directory \".*?\"\\)");

    /**
     * Creates one from a git that gave no answer: only one ended at its limit did not answer in
     * time, and any other says what failed.
     *
     * @param failed The run, with every lent value taken out of what git wrote.
     * @return It.
     */
    static OrganizationUnreachable ofRun(final CommandException failed) {
        if (failed.timedOut()) {
            return new OrganizationUnreachable(
                    "the organization's repository did not answer in time",
                    OrganizationUnreachable.Cause.TIMEOUT,
                    null);
        }
        final Throwable cause = failed.getCause();
        final String why =
                failed.outOfMemory()
                        ? "it reached its limit of memory"
                        : cause == null
                                ? ""
                                : org.fuin.porelo.vault.RegistryText.printable(
                                        IN_FOLDER
                                                .matcher(String.valueOf(cause.getMessage()))
                                                .replaceFirst(""));
        return fromGit(
                "git failed while the organization's repository was read"
                        + (why.isEmpty()
                                ? ""
                                : ": " + (why.length() > SAID ? why.substring(0, SAID) : why)),
                failed.standardError());
    }

    /**
     * Joins git's lines with the lent values taken out of the whole text, so that a value git
     * wrapped across two lines is found as well as one on a line.
     */
    private static String joinedWithout(
            final String lines, final java.util.Collection<String> lent) {
        final String flat = lines.replace("\r", "");
        final String unbroken = flat.replace("\n", "");
        final String cleared = withoutLent(unbroken, lent);
        return cleared.equals(unbroken) ? withoutLent(flat, lent).replace("\n", "; ") : cleared;
    }

    /**
     * Returns what git wrote with every lent value taken out, its lines kept.
     *
     * @param standardError What git wrote.
     * @param lent What the run was lent.
     * @return The text without them.
     */
    static String without(final String standardError, final java.util.Collection<String> lent) {
        final String unbroken = standardError.replace("\r", "").replace("\n", "");
        final String cleared = withoutLent(unbroken, lent);
        return cleared.equals(unbroken) ? withoutLent(standardError, lent) : cleared;
    }

    /** Stands where a value lent to git was. */
    private static final String REMOVED = "[a lent value]";

    /**
     * Removes every lent value from what git wrote, the longest first, so that no form of a value
     * is left half removed by a shorter one inside it.
     */
    private static String withoutLent(
            final String standardError, final java.util.Collection<String> lent) {
        String said = standardError;
        for (final String value :
                lent.stream()
                        .filter(each -> !each.isBlank())
                        .sorted(java.util.Comparator.comparingInt(String::length).reversed())
                        .toList()) {
            said = said.replace(value, REMOVED);
        }
        return said;
    }

    private static OrganizationUnreachable.Cause causeOf(final String said) {
        if (said.contains("Host key verification failed")
                || said.contains("REMOTE HOST IDENTIFICATION HAS CHANGED")) {
            return OrganizationUnreachable.Cause.HOST_KEY;
        }
        if (said.contains("Permission denied")
                || said.contains("Authentication failed")
                || said.contains("could not read Username")
                || said.contains("The requested URL returned error: 401")
                || said.contains("The requested URL returned error: 403")) {
            return OrganizationUnreachable.Cause.KEY_REFUSED;
        }
        if (said.contains("Could not resolve host")
                || said.contains("Network is unreachable")
                || said.contains("No route to host")
                || said.contains("Connection refused")
                || said.contains("Connection timed out")
                || said.contains("Failed to connect")) {
            return OrganizationUnreachable.Cause.NO_NETWORK;
        }
        return OrganizationUnreachable.Cause.UNREACHABLE;
    }
}
