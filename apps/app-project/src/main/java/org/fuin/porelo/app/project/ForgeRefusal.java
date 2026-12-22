package org.fuin.porelo.app.project;

import org.fuin.porelo.app.model.MissingCredential;
import org.jspecify.annotations.Nullable;

/**
 * Why a forge instance did not answer with all its repositories.
 *
 * @param instance The instance's address.
 * @param reason Why, as the contract names it.
 * @param detail The same for a person, in Porelo's own words: never what a forge or an adapter
 *     wrote.
 * @param missing What to store, or {@code null} when nothing to store would help.
 */
public record ForgeRefusal(
        String instance, Reason reason, String detail, @Nullable MissingCredential missing) {

    /** The reasons the contract names. */
    public enum Reason {

        /** Nothing is held that answers for the person there. */
        NO_CREDENTIAL("no-credential"),

        /** What is held lies in a vault that is shut. */
        VAULT_LOCKED("vault-locked"),

        /** The forge does not honor what is held. */
        CREDENTIAL_REFUSED("credential-refused"),

        /** The adapter lists no repositories. */
        NOT_SUPPORTED("not-supported"),

        /** The forge takes no more requests for now. */
        RATE_LIMITED("rate-limited"),

        /** The forge or its adapter did not answer. */
        UNREACHABLE("unreachable"),

        /** What came back could not be read. */
        FORGE_ANSWER("forge-answer"),

        /** More came back than is shown, or rows that cannot be. */
        BOUNDS("bounds");

        private final String wire;

        Reason(final String wire) {
            this.wire = wire;
        }

        /**
         * Returns the reason as the contract spells it.
         *
         * @return The word.
         */
        public String wire() {
            return wire;
        }
    }
}
