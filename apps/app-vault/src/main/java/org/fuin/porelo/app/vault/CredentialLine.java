package org.fuin.porelo.app.vault;

import org.fuin.porelo.core.credential.Credential;

/** Says one credential record in one line, never its secret. */
final class CredentialLine {

    private CredentialLine() {}

    /**
     * Says whether the instance confirmed the account.
     *
     * @param record The credential.
     * @return {@code confirmed} or {@code not confirmed}.
     */
    static String confirmation(final Credential record) {
        return record.confirmed() ? "confirmed" : "not confirmed";
    }

    /**
     * Returns the line, such as {@code robin at forge https://forge.example/ (token)}.
     *
     * @param record The credential.
     * @return The line, naming the record's id when it names no account.
     */
    static String of(final Credential record) {
        final String who = record.account() == null ? record.id() : record.account().login();
        return who
                + " at "
                + record.instance().adapter()
                + " "
                + record.prefix()
                + (record.exception() == null ? "" : " [" + record.exception().service() + "]")
                + " ("
                + record.kind()
                + ")";
    }
}
