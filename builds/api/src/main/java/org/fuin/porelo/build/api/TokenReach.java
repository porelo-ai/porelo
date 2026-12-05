package org.fuin.porelo.build.api;

import java.util.Locale;
import java.util.Objects;

/**
 * How far a token reaches for one thing a move asks of it in an organization.
 *
 * @param need What the move asks.
 * @param permission The forge's own name for the permission, for display only.
 * @param state Whether the token has it.
 */
public record TokenReach(Need need, String permission, State state) {

    /**
     * Refuses a missing part.
     *
     * @param need What the move asks.
     * @param permission The forge's name for it.
     * @param state Whether the token has it.
     */
    public TokenReach {
        Objects.requireNonNull(need, "need");
        Answers.required(permission, "permission");
        Objects.requireNonNull(state, "state");
    }

    /** What a move asks of a token, in the order the directory answers them. */
    public enum Need {
        /** Reading an organization's members. */
        MEMBERS,
        /** Administering a repository. */
        ADMINISTRATION,
        /** Reading and writing a repository's contents. */
        CONTENTS,
        /** Changing a repository's workflows. */
        WORKFLOWS;

        /**
         * Returns the need's name on the wire.
         *
         * @return Lower case.
         */
        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** Whether the token has what a need asks. */
    public enum State {
        /** It has it. */
        READY,
        /** The forge refused for want of it. */
        MISSING,
        /** The forge did not say, such as for a rate limit or a single sign-on refusal. */
        UNKNOWN;

        /**
         * Returns the state's name on the wire.
         *
         * @return Lower case.
         */
        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }
}
