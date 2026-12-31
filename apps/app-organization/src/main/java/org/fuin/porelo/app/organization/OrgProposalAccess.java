package org.fuin.porelo.app.organization;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.FollowCredential;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.access.FetchAccess;

/** Lends the organization's declared token to its same-forge proposal branch and fork. */
public final class OrgProposalAccess {
    private OrgProposalAccess() {}

    /** Public for the tests that use it, which live in another package. */
    public static FetchAccess lent(AccountContext machine, OrganizationForge organization) {
        final FetchAccess usual =
                OrganizationAccess.lent(
                        machine,
                        machine.environment().apply(OrganizationAccess.AGENT),
                        organization);
        return lent(machine, organization, usual).answeringWithin(usual.firstAnswer());
    }

    private static FetchAccess lent(
            final AccountContext machine,
            final OrganizationForge organization,
            final FetchAccess usual) {
        return target -> {
            if (!organization.repository().startsWith("https://")
                    || !target.startsWith("https://")) {
                return usual.lend(target);
            }
            try {
                ForgeAddress.of(target);
            } catch (IllegalArgumentException ex) {
                // The forge named it, for a proposal's branch or fork; its words quote nothing of
                // the address, which may hold a token.
                throw new Refused(
                        Refused.CANNOT_SAY,
                        "the forge named a proposal's repository by no forge repository address: "
                                + ex.getMessage(),
                        null);
            }
            final FollowCredential credential =
                    FollowCredential.openForOrganization(machine, target, organization);
            if (credential == null) {
                return usual.lend(target);
            }
            return new FetchAccess.Lease() {
                @Override
                public Map<String, String> environment() {
                    final Map<String, String> values =
                            new LinkedHashMap<>(credential.environment());
                    final String socket = machine.environment().apply(OrganizationAccess.AGENT);
                    // Never a declared credential's value taken for the agent.
                    if (socket != null
                            && !socket.isEmpty()
                            && !credential.secretsLent().contains(socket))
                        values.putIfAbsent(OrganizationAccess.AGENT, socket);
                    return Map.copyOf(values);
                }

                @Override
                public List<String> arguments() {
                    return credential.arguments();
                }

                @Override
                public java.util.Set<String> lent() {
                    return credential.secretsLent();
                }

                @Override
                public void close() {
                    credential.close();
                }
            };
        };
    }
}
