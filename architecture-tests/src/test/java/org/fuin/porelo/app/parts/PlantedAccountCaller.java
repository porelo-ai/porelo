package org.fuin.porelo.app.parts;

import org.fuin.porelo.app.account.AccountContext;

/**
 * A class that reaches the vault through the account's part of the context, as no new class may;
 * read only by {@code ContextAccessorCallersTest}.
 */
public final class PlantedAccountCaller {

    private PlantedAccountCaller() {}

    /**
     * Returns the vault.
     *
     * @param machine The account's part of the context.
     * @return The vault, typed as nothing in particular.
     */
    public static Object vault(final AccountContext machine) {
        return machine.vault();
    }
}
