package org.fuin.porelo.agent.api;

import org.jspecify.annotations.Nullable;

/**
 * One thing an agent finds of itself on this machine.
 *
 * <p>Presence only, never a credential's value: every field is a closed set apart from the path and
 * the provider, and there is deliberately no free text, which would give a value a place to travel.
 *
 * @param what What was found.
 * @param path Absolute path it was found at, or {@code null}.
 * @param signedIn For a sign-in, its state, or {@code null}.
 * @param importable For a sign-in, whether {@code vault import} can take this route, or {@code
 *     null}.
 * @param provider For a sign-in, a provider of this agent's definition where known, or {@code
 *     null}.
 * @param kind For a sign-in, its kind where known, or {@code null}.
 */
public record Finding(
        What what,
        @Nullable String path,
        @Nullable SignedIn signedIn,
        @Nullable Boolean importable,
        @Nullable String provider,
        @Nullable Kind kind) {

    /** The longest path Porelo keeps, in bytes. */
    static final int LONGEST_PATH = 4096;

    /** What a finding says. */
    public enum What {

        /** The tool's configuration is there. */
        CONFIGURATION("configuration"),

        /** One way of being signed in, or its absence. */
        SIGN_IN("sign-in");

        private final String wire;

        What(final String wire) {
            this.wire = wire;
        }

        /**
         * Returns the name this has on the wire.
         *
         * @return The name.
         */
        public String wire() {
            return wire;
        }
    }

    /** The state of a sign-in. */
    public enum SignedIn {

        /** Signed in. */
        SIGNED_IN,

        /** Not signed in, or a file that cannot be used. */
        NOT_SIGNED_IN,

        /** The agent cannot tell, which is never the same as not signed in. */
        CANNOT_SAY
    }

    /** The kind of a sign-in. */
    public enum Kind {

        /** A subscription. */
        SUBSCRIPTION,

        /** An API key. */
        API_KEY
    }

    /**
     * Returns the finding of an agent that cannot tell.
     *
     * @return A sign-in with {@link SignedIn#CANNOT_SAY}.
     */
    public static Finding cannotSay() {
        return new Finding(What.SIGN_IN, null, SignedIn.CANNOT_SAY, null, null, null);
    }
}
