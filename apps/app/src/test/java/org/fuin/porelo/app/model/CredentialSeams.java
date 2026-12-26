package org.fuin.porelo.app.model;

import java.io.IOException;
import java.util.List;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.core.credential.Credential;

/**
 * Reaches the credential area's members that are there for tests, from their own package, so they
 * stay out of reach of other packages: adapters' descriptions given instead of read, and a record
 * written with no check.
 */
public final class CredentialSeams {

    private CredentialSeams() {}

    /**
     * Gives declarations the adapters' descriptions instead of asking the installed adapters.
     *
     * @param declarations The declarations under test.
     * @param rows What the adapters describe.
     * @return The declarations.
     */
    public static CredentialDeclarations describedBy(
            final CredentialDeclarations declarations, final List<ForgeAdapters.Described> rows) {
        return declarations.describedBy(rows);
    }

    /**
     * Gives the credential needs the adapters' descriptions instead of asking the installed
     * adapters.
     *
     * @param needs The needs under test.
     * @param rows What the adapters describe.
     * @return The needs.
     */
    static NeedCredentials describedBy(
            final NeedCredentials needs, final List<ForgeAdapters.Described> rows) {
        return needs.describedBy(rows);
    }

    /**
     * Writes a record as it is, with no value, account or collision check.
     *
     * @param declarations Where it is written.
     * @param record The record.
     * @throws IOException If the registry cannot be written.
     */
    public static void recordOnly(
            final CredentialDeclarations declarations, final Credential record) throws IOException {
        declarations.recordOnly(record);
    }
}
