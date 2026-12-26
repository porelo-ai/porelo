package org.fuin.porelo.app.organization;

import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.organization.ForgeReadKeys;

/**
 * Hands a read-key command a forge in a test, from the command's own package, so the field that
 * replaces the forge stays out of reach of other packages.
 */
public final class OrgReadKeySeams {

    private OrgReadKeySeams() {}

    /** What a test answers in the forge's place. */
    @FunctionalInterface
    public interface Asks {
        /**
         * Returns the forge's read keys for the repository.
         *
         * @param machine The machine.
         * @param organization The repository's ssh address and its forge's adapter.
         * @param token The token the command read.
         * @return The read keys.
         */
        ForgeReadKeys at(AccountContext machine, OrganizationForge organization, String token);
    }

    /**
     * Makes the read-key command ask the test's forge.
     *
     * @param command The add-read-key or remove-read-key command, as picocli holds it.
     * @param asks What answers in the forge's place.
     */
    public static void answering(final Object command, final Asks asks) {
        ((OrgReadKeyCommand) command).forge = asks::at;
    }
}
