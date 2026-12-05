package org.fuin.porelo.app;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.access.FetchAccess;

/** Lends the organization's declared token to its same-forge proposal branch and fork. */
final class OrgProposalAccess {
    private OrgProposalAccess() {}

    static FetchAccess lent(PoreloContext machine, ForgeAddress organization) {
        final FetchAccess usual = OrganizationAccess.lent(machine);
        return target -> {
            if (!organization.url().startsWith("https://") || !target.startsWith("https://")) {
                return usual.lend(target);
            }
            final ForgeAddress destination;
            try {
                destination = ForgeAddress.of(target);
            } catch (IllegalArgumentException ex) {
                // The forge named it, for a proposal's branch or fork; its words quote nothing of
                // the address, which may hold a token.
                throw new Refused(
                        Refused.CANNOT_SAY,
                        "the forge named a proposal's repository by no forge repository address: "
                                + ex.getMessage(),
                        null);
            }
            final Credential declared =
                    new NeedCredentials(machine).git(organization.url(), "fetch");
            if (!destination.forge().equals(organization.forge())
                    || !destination.repository().equals(organization.repository())
                    || new NeedCredentials(machine).git(target, "fetch") != null
                    || declared == null
                    || !"token".equals(declared.kind())) {
                return usual.lend(target);
            }
            final FollowCredential credential =
                    FollowCredential.open(machine, target, "organization", "git", declared);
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
