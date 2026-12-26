package org.fuin.porelo.app.identity;

import org.fuin.porelo.app.TestOrganization;
import org.fuin.porelo.app.TokenForge;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.GivenToken;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.organization.IdentitySource;

/**
 * A test's organization, opened as one whose forge says who owns it only to a token.
 *
 * @param forge The forge.
 */
record ClosedOrganization(TokenForge forge) {

    IdentityOrganization.Opener opener(final TestOrganization organization) {
        return new IdentityOrganization.Opener() {
            @Override
            public IdentityOrganization.Opened open(
                    final AccountContext context, final OrganizationForge asked) {
                return opened(forge.asks(null), context, asked);
            }

            @Override
            public IdentityOrganization.Opened open(
                    final AccountContext context,
                    final OrganizationForge asked,
                    final GivenToken given) {
                return opened(
                        given.over(context, asked, forge.asks(given.taken(asked)), forge::asks),
                        context,
                        asked);
            }

            private IdentityOrganization.Opened opened(
                    final IdentitySource identities,
                    final AccountContext context,
                    final OrganizationForge asked) {
                organization.identities(identities);
                return organization.opener().open(context, asked);
            }
        };
    }
}
