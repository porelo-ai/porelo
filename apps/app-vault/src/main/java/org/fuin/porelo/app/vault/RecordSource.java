package org.fuin.porelo.app.vault;

import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.oauth.TokenPurchase;
import org.fuin.porelo.vault.oauth.TokenSource;

/**
 * A model provider's record as the broker sends it: the token and what goes beside it come from one
 * reading, since a new sign-in may be of another account.
 */
interface RecordSource extends TokenSource {

    /**
     * Returns the record as an entry reads, usable now.
     *
     * @return The token as the value, and the carried values among the settings.
     * @throws TokenPurchase.Refused When there is none.
     */
    VaultEntry entry() throws TokenPurchase.Refused;

    @Override
    default String current() throws TokenPurchase.Refused {
        return entry().value();
    }
}
