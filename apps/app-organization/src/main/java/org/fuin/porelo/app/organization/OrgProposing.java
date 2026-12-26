package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.account.ReviewAdapter;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.OrganizationWrites.Acting;
import org.fuin.porelo.organization.access.CommitSigning;
import org.fuin.porelo.organization.access.OrganizationKeeping;
import org.fuin.porelo.organization.access.Proposals;
import org.fuin.porelo.vault.PersonCard;
import org.jspecify.annotations.Nullable;

/** The proposal commands' credentials and output, without a dependency on the vault's commands. */
abstract class OrgProposing extends OrgReading {
    @FunctionalInterface
    interface Opening {
        Proposals open(AccountContext machine) throws IOException;
    }

    @FunctionalInterface
    interface Actor {
        Acting of(AccountContext machine) throws IOException;
    }

    Opening proposals = OrgProposing::real;
    Actor actor = OrgProposing::acting;

    private static Proposals real(AccountContext machine) throws IOException {
        final OrganizationForge organization = OrgAccess.required(machine);
        String repository = organization.repository();
        ForgeAddress address = organization.address();
        final OrganizationAccess.ForgeReach reach = reach(machine, organization);
        final @Nullable String trusted = OrgWriting.current(machine, OrgAccess.REAL);
        String socket = machine.environment().apply(OrganizationAccess.AGENT);
        return OrganizationKeeping.found()
                .proposals(
                        machine.runner(),
                        repository,
                        address.organization(),
                        OrgProposalAccess.lent(machine, organization),
                        OrgAccess.real(machine, organization).identities(),
                        CommitSigning.agent(socket == null ? "" : socket),
                        new ForgeCardProposals(
                                address,
                                reach.adapter(),
                                reach.access(),
                                () -> ReviewAdapter.started(machine, reach.adapter())),
                        Clock.systemUTC())
                .standingAt(trusted);
    }

    /**
     * The forge's adapter and the token lent to it; none lendable, or no single adapter for the
     * forge's own instance, is refused before anything is asked.
     */
    private static OrganizationAccess.ForgeReach reach(
            final AccountContext machine, final OrganizationForge organization) {
        final OrganizationAccess.@Nullable ForgeReach reach;
        try {
            reach = OrganizationAccess.forgeReach(machine, organization);
        } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    organization.adapter() != null
                            ? String.valueOf(ex.getMessage())
                            : "no single forge adapter answers for "
                                    + OrganizationForge.instance(organization.address())
                                    + ": install the forge's adapter, then ask again",
                    null);
        }
        if (reach == null)
            throw new Refused(
                    Refused.CANNOT_SAY,
                    machine.hasVault()
                            ? "no forge token can be lent: unlock the vault or declare a token for this forge, then ask again"
                            : "a proposed card is made and judged on the forge with your own token there, and this"
                                    + " computer has no Porelo-Vault to keep one in: ask again where Porelo"
                                    + " holds a vault, which 'porelo vault init' makes",
                    null);
        return reach;
    }

    private static Acting acting(AccountContext machine) throws IOException {
        PersonCard card = OrgWriting.ownCard(machine);
        return new Acting(
                card.login(),
                PersonCard.keyLine(
                        OrgWriting.served(
                                machine,
                                machine.environment().apply(OrganizationAccess.AGENT),
                                card.fingerprint())));
    }

    /**
     * Answers through the proposals, an organization repository that cannot be reached or read
     * answered as one that cannot say, as every other organization command answers it.
     */
    @Override
    final Map<String, @Nullable Object> answer(AccountContext machine) throws IOException {
        try {
            return proposed(machine);
        } catch (OrganizationUnreachable ex) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    ex instanceof OrganizationUnreachable.NotTaken
                            ? ex.getMessage() + ": ask again"
                            : ForgeAddress.withoutUserinfoIn(String.valueOf(ex.getMessage()))
                                    + "; a change may have been made: ask again",
                    null);
        }
    }

    /**
     * Answers the command through the proposals.
     *
     * @param machine The machine's context.
     * @return The answer.
     * @throws IOException If it cannot be answered.
     */
    abstract Map<String, @Nullable Object> proposed(AccountContext machine) throws IOException;

    static Map<String, @Nullable Object> result(Proposals.Result result) {
        Map<String, @Nullable Object> answer = new LinkedHashMap<>();
        answer.put("state", result.state());
        answer.put("pullRequest", result.pullRequest());
        return answer;
    }

    @Override
    void text(Map<String, @Nullable Object> answer) {
        line(String.valueOf(answer.get("state")));
        if (answer.get("pullRequest") instanceof String url) line(url);
    }
}
