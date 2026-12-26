package org.fuin.porelo.app.model;

import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.vault.oauth.OAuthHttp;

/** How the authorization service of a vault entry is reached. */
public final class EntryService {

    private EntryService() {}

    /**
     * Returns how an entry's service is reached. A trace names the service by its provider, and by
     * a fixed word where the entry's name is a person's own: that name never leaves the machine.
     *
     * @param context Where the providers are declared.
     * @param entry The entry's name.
     * @param http What sends the requests.
     * @return The service.
     */
    public static OAuthHttp reached(
            final PoreloContext context, final String entry, final Http http) {
        return new OAuthHttp(
                http, context.declaredProviders().isProvider(entry) ? entry : OAuthHttp.UNNAMED);
    }
}
