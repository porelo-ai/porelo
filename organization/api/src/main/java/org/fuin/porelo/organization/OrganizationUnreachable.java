package org.fuin.porelo.organization;

import java.io.IOException;
import org.jspecify.annotations.Nullable;

/**
 * The organization could not be reached: the one failure a store's last kept answer is an answer
 * to. Whatever keeps the organization says why with one of the causes below, and what its own tools
 * said, cleaned of every value lent to them.
 */
public class OrganizationUnreachable extends IOException {

    private static final long serialVersionUID = 1L;

    /** Why it was not reached, as a named value a person's display renders. */
    public enum Cause {
        /** The transport did not trust the forge's host key. */
        HOST_KEY("host-key"),
        /** The forge refused the key or the credential offered. */
        KEY_REFUSED("key-refused"),
        /** The forge says that this person may not read the repository. */
        NOT_ALLOWED("not-allowed"),
        /**
         * The forge finds no such repository; several say the same of one this person may not read.
         */
        MISSING_OR_NOT_ALLOWED("missing-or-not-allowed"),
        /** The forge's name was not resolved, or no connection came about. */
        NO_NETWORK("no-network"),
        /** The asking did not end in time. */
        TIMEOUT("timeout"),
        /** Anything else. */
        UNREACHABLE("unreachable");

        private final String word;

        Cause(final String word) {
            this.word = word;
        }

        /**
         * Returns its name in an answer.
         *
         * @return The word.
         */
        public String word() {
            return word;
        }
    }

    private final Cause cause;

    private final @Nullable String said;

    /**
     * Creates one with nothing said by the tools that asked.
     *
     * @param message What a person reads.
     */
    public OrganizationUnreachable(final String message) {
        this(message, Cause.UNREACHABLE, null);
    }

    /**
     * Creates one with its cause and what the tools that asked said.
     *
     * @param message What a person reads.
     * @param cause Why.
     * @param said What the tools said, cleaned, or {@code null}.
     */
    public OrganizationUnreachable(
            final String message, final Cause cause, final @Nullable String said) {
        super(message);
        this.cause = cause;
        this.said = said;
    }

    /**
     * Returns why.
     *
     * @return The cause.
     */
    public Cause cause() {
        return cause;
    }

    /**
     * Returns what the tools that asked said, never the forge's own words.
     *
     * @return It, or {@code null} when there is nothing.
     */
    public @Nullable String said() {
        return said;
    }

    /**
     * The organization was reached and did not take a change, or the answer that it did was lost.
     */
    public static final class NotTaken extends OrganizationUnreachable {

        private static final long serialVersionUID = 1L;

        /** Creates one. */
        public NotTaken() {
            super(
                    "the organization's repository did not take the change: see whether this person"
                            + " may push there. It may have been made all the same");
        }
    }

    /**
     * The organization was reached and holds nothing yet: a person may still prepare a first card
     * for it. Anyone with no use for that goes on treating it as unreachable, since nothing can be
     * read.
     */
    public static final class Empty extends OrganizationUnreachable {

        private static final long serialVersionUID = 1L;

        /**
         * Creates one.
         *
         * @param message What a person reads.
         */
        public Empty(final String message) {
            super(message);
        }
    }
}
