package org.fuin.porelo.gate;

import java.util.List;

/**
 * Why a change another machine holds is not merged and signed here: each case by its own type, so a
 * caller answers it by name and never reads a sentence.
 */
public abstract sealed class MergeRefused extends GateException {

    private static final long serialVersionUID = 1L;

    private MergeRefused(final String message) {
        super(message);
    }

    /** A value of the call is none this takes. */
    public static final class NotTaken extends MergeRefused {

        private static final long serialVersionUID = 1L;

        private final String parameter;

        /**
         * Constructor.
         *
         * @param parameter The value's name in the call.
         * @param why Why it is not taken.
         */
        public NotTaken(final String parameter, final String why) {
            super(parameter + ": " + why);
            this.parameter = parameter;
        }

        /**
         * @return The value's name in the call.
         */
        public String parameter() {
            return parameter;
        }
    }

    /** The bundle's head is not the commit the person reviewed. */
    public static final class Moved extends MergeRefused {

        private static final long serialVersionUID = 1L;

        private final String name;

        private final String reviewed;

        private final String now;

        public Moved(final String name, final String reviewed, final String now) {
            super(
                    "'"
                            + name
                            + "' moved since it was reviewed: "
                            + reviewed
                            + " was read, the bundle holds "
                            + now);
            this.name = name;
            this.reviewed = reviewed;
            this.now = now;
        }

        /**
         * @return The change's name.
         */
        public String name() {
            return name;
        }

        /**
         * @return The commit the person reviewed.
         */
        public String reviewed() {
            return reviewed;
        }

        /**
         * @return The commit the bundle holds.
         */
        public String now() {
            return now;
        }
    }

    /** The branch holds the change already. */
    public static final class AlreadyThere extends MergeRefused {

        private static final long serialVersionUID = 1L;

        private final String name;

        public AlreadyThere(final String name) {
            super("the branch already holds '" + name + "', so there is nothing to merge");
            this.name = name;
        }

        /**
         * @return The change's name.
         */
        public String name() {
            return name;
        }
    }

    /** The change does not merge without a person's hand. */
    public static final class Conflict extends MergeRefused {

        private static final long serialVersionUID = 1L;

        private final List<String> files;

        public Conflict(final List<String> files) {
            super("the change does not merge onto the branch: " + files.size() + " in conflict");
            this.files = List.copyOf(files);
        }

        /**
         * @return The files in conflict.
         */
        public List<String> files() {
            return files;
        }
    }

    /** The bundle, what it unpacks to, or what the person would have to see is too large. */
    public static final class TooLarge extends MergeRefused {

        private static final long serialVersionUID = 1L;

        private final long bytes;

        private final long limit;

        /**
         * Constructor.
         *
         * @param name The change's name.
         * @param bytes Its size; what was counted when it passed the limit, where counting ended
         *     there.
         * @param limit The most it may have.
         */
        public TooLarge(final String name, final long bytes, final long limit) {
            super(
                    "'"
                            + name
                            + "' takes more than is taken to show it whole ("
                            + bytes
                            + " bytes, at most "
                            + limit
                            + "): fetch "
                            + GitGate.INCOMING
                            + name
                            + " with git from the machine that holds it, read it, merge it signed"
                            + " and push it");
            this.bytes = bytes;
            this.limit = limit;
        }

        /**
         * @return Its size, or what was counted when it passed the limit.
         */
        public long bytes() {
            return bytes;
        }

        /**
         * @return The most it may have.
         */
        public long limit() {
            return limit;
        }
    }

    /** The organization names another repository for the project. */
    public static final class NotTheProjects extends MergeRefused {

        private static final long serialVersionUID = 1L;

        private final String address;

        private final String expected;

        /**
         * Constructor.
         *
         * @param address The address given.
         * @param expected The one the organization names.
         */
        public NotTheProjects(final String address, final String expected) {
            super("the organization names " + expected + " for this project, not " + address);
            this.address = address;
            this.expected = expected;
        }

        /**
         * @return The address given.
         */
        public String address() {
            return address;
        }

        /**
         * @return The one the organization names.
         */
        public String expected() {
            return expected;
        }
    }

    /** Neither git nor the person's card names an author. */
    public static final class NoAuthor extends MergeRefused {

        private static final long serialVersionUID = 1L;

        /** Constructor. */
        public NoAuthor() {
            super("neither git here nor a card of yours gives a name and an address to merge as");
        }
    }

    /** No credential of the person answers the repository's need. */
    public static final class NoCredential extends MergeRefused {

        private static final long serialVersionUID = 1L;

        private final String outcome;

        private final String detail;

        /**
         * Constructor.
         *
         * @param outcome What a check of the credential answers.
         * @param detail What to do.
         */
        public NoCredential(final String outcome, final String detail) {
            super(detail);
            this.outcome = outcome;
            this.detail = detail;
        }

        /**
         * @return What a check of the credential answers.
         */
        public String outcome() {
            return outcome;
        }

        /**
         * @return What to do.
         */
        public String detail() {
            return detail;
        }
    }

    /** No agent was reached, or it serves no key that signs. */
    public static final class NoKey extends MergeRefused {

        private static final long serialVersionUID = 1L;

        private final String detail;

        /**
         * Constructor.
         *
         * @param detail Which of the two, and what to do.
         */
        public NoKey(final String detail) {
            super(detail);
            this.detail = detail;
        }

        /**
         * @return Which of the two, and what to do.
         */
        public String detail() {
            return detail;
        }
    }

    /** The repository cannot be reached or read, or has no such branch. */
    public static final class Unreadable extends MergeRefused {

        private static final long serialVersionUID = 1L;

        private final String cause;

        private final String detail;

        private final String fix;

        /**
         * Constructor.
         *
         * @param cause The cause's name.
         * @param detail What happened, never in the remote's words.
         * @param fix The command that helps, or "".
         */
        public Unreadable(final String cause, final String detail, final String fix) {
            super(detail);
            this.cause = cause;
            this.detail = detail;
            this.fix = fix;
        }

        /**
         * @return The cause's name.
         */
        public String why() {
            return cause;
        }

        /**
         * @return What happened.
         */
        public String detail() {
            return detail;
        }

        /**
         * @return The command that helps, or "".
         */
        public String fix() {
            return fix;
        }
    }

    /** The branch is no longer at the commit shown; nothing was pushed. */
    public static final class BranchMoved extends MergeRefused {

        private static final long serialVersionUID = 1L;

        private final String branch;

        private final String now;

        public BranchMoved(final String branch, final String now) {
            super("the branch " + branch + " moved to " + now + "; nothing was pushed");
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
         * @return Where the branch stands.
         */
        public String now() {
            return now;
        }
    }

    /** The merge was not signed, or not by the key chosen; nothing was pushed. */
    public static final class NotSigned extends MergeRefused {

        private static final long serialVersionUID = 1L;

        private final String detail;

        public NotSigned(final String detail) {
            super(detail);
            this.detail = detail;
        }

        /**
         * @return Which, and in whose words.
         */
        public String detail() {
            return detail;
        }
    }

    /** The preparation is not known: used, over, or of an earlier daemon. */
    public static final class Gone extends MergeRefused {

        private static final long serialVersionUID = 1L;

        /** Constructor. */
        public Gone() {
            super("this preparation was used or is over: prepare the merge anew");
        }
    }

    /** The repository did not take the merge, or whether it did cannot be told. */
    public static final class NotPushed extends MergeRefused {

        private static final long serialVersionUID = 1L;

        private final String detail;

        public NotPushed(final String detail) {
            super(detail);
            this.detail = detail;
        }

        /**
         * @return Which, never in the remote's words.
         */
        public String detail() {
            return detail;
        }
    }
}
