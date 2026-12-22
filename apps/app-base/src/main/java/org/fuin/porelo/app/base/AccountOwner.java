package org.fuin.porelo.app.base;

import org.fuin.porelo.contracts.http.Caller;

/**
 * The account's owner as a caller: who decides at the account's terminal, and on the daemon's own
 * socket, which lets in only the account's user.
 */
public final class AccountOwner {

    private AccountOwner() {}

    /**
     * Returns the owner of the account this process runs as.
     *
     * @return The owner, by the login the JVM read from the account database for its uid.
     */
    public static Caller.Owner current() {
        return new Caller.Owner(System.getProperty("user.name", ""));
    }
}
