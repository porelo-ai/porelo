package org.fuin.porelo.app.model;

import org.fuin.porelo.app.account.GitCredentialNames;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;

/** Tells whether what a use needs is ready, before it is used and without a network call. */
public final class CredentialCheck {

    private CredentialCheck() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Says whether the credential git needs at an address is ready, without a network call.
     *
     * @param context The machine.
     * @param url The repository's address.
     * @return The check, naming what to do when nothing answers or two answer equally.
     */
    public static CredentialDeclarations.Check git(final PoreloContext context, final String url) {
        final Credential declared;
        try {
            declared = new NeedCredentials(context).git(url, null);
        } catch (CredentialRefusal ex) {
            return new CredentialDeclarations.Check(
                    CredentialDeclarations.Outcome.NO_CREDENTIAL,
                    null,
                    "",
                    String.valueOf(ex.getMessage()));
        }
        if (declared != null) {
            return new CredentialDeclarations(context).checkRecorded(declared, url);
        }
        if (GitCredentialNames.kindOf(url) == GitCredentialNames.Kind.NONE) {
            return new CredentialDeclarations.Check(
                    CredentialDeclarations.Outcome.NOT_NEEDED,
                    null,
                    "",
                    "nothing authenticates to a local path");
        }
        return new CredentialDeclarations.Check(
                CredentialDeclarations.Outcome.NO_CREDENTIAL,
                null,
                "",
                "nothing here reaches "
                        + url
                        + (GitCredentialNames.impliesNoToken(url)
                                ? " - " + CredentialDeclarations.NO_IMPLIED_TOKEN
                                : " - declare a credential for it with 'porelo credentials"
                                        + " declare', or store one"));
    }
}
