package org.fuin.porelo.app.account;

import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.vault.VaultEntry;

/**
 * The vault's name spaces that are not a person's credentials: a task's entries, an account's
 * grants and client registrations, what a transport handed back, a host's identity.
 *
 * <p>Here, below every area, because the machine's context reads the vault and leaves them out, and
 * the task's, the vault's and the messaging areas each write one of them.
 */
public final class VaultNames {

    /** Where a task's own entries are. */
    public static final String TASK_PREFIX = "task/";

    /** Where an account's grants are - the refresh token a person granted once for a service. */
    public static final String GRANT_PREFIX = "grant/";

    /**
     * Where the client secret accompanying a renewable sign-in is kept, hidden beside its grant.
     */
    public static final String CLIENT_SECRET_PREFIX = "client-secret/";

    /**
     * Where what a transport handed back is - the account's, a project's, a task's secrets for its
     * conversation.
     */
    public static final String TRANSPORT_PREFIX = "transport/";

    /**
     * Where a client Porelo registered itself with a service is kept - the registration access
     * token and the registration's URL, for deleting it there again.
     */
    public static final String REGISTRATION_PREFIX = "registration/";

    /**
     * Where a host's identity is kept - its organization read key, its repositories' read keys and
     * its SSH host keys - for each later rental of that host. Only the daemon's own methods for it
     * write it.
     */
    public static final String HOST_IDENTITY_PREFIX = "host-identity/";

    /** Where a credential record keeps its bound secret. */
    public static final String CREDENTIAL_PREFIX = "credential/";

    private VaultNames() {}

    /**
     * Tells whether a name is in one of these name spaces, which no person puts or removes by hand.
     *
     * @param name An entry's name.
     * @return true when it is a task's, a grant's, a client registration's, a transport's or a
     *     host's identity.
     */
    public static boolean reserved(String name) {
        return name.startsWith(CREDENTIAL_PREFIX)
                || name.startsWith(TASK_PREFIX)
                || name.startsWith(GRANT_PREFIX)
                || name.startsWith(CLIENT_SECRET_PREFIX)
                || name.startsWith(REGISTRATION_PREFIX)
                || name.startsWith(TRANSPORT_PREFIX)
                || name.startsWith(HOST_IDENTITY_PREFIX);
    }

    /**
     * Leaves these entries out of what the vault holds, for anything that lists or chooses
     * credentials.
     *
     * @param entries Everything the vault holds.
     * @return Only the credentials.
     */
    public static Map<String, VaultEntry> credentialsOnly(Map<String, VaultEntry> entries) {
        final Map<String, VaultEntry> credentials = new LinkedHashMap<>();
        entries.forEach(
                (name, entry) -> {
                    if (!reserved(name)) {
                        credentials.put(name, entry);
                    }
                });
        return credentials;
    }
}
