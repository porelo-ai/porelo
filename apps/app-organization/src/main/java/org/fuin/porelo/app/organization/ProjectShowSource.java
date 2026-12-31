package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.account.UnattendedGit;
import org.fuin.porelo.app.account.VaultOpening;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.OrganizationQuestions.Member;
import org.fuin.porelo.organization.OrganizationQuestions.Person;
import org.fuin.porelo.organization.access.CommitSigning;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.organization.access.KeptStore;
import org.fuin.porelo.organization.access.OrganizationKeeping;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.jspecify.annotations.Nullable;

/** A checked kept address permits a fetch, never a judgment with kept keys. */
final class ProjectShowSource implements AutoCloseable {
    record Source(String project, String address, Member member, Person person) {
        static @Nullable Source of(
                String project, @Nullable String login, OrganizationQuestions state) {
            if (login == null
                    || !state.whole()
                    || state.getProjects().stream()
                            .noneMatch(each -> each.project().equals(project) && each.filed())) {
                return null;
            }
            final String address = state.getProjectRepository(project).orElse(null);
            final Member member =
                    state.getProjectMembers(project).orElse(List.of()).stream()
                            .filter(each -> each.login().equals(login))
                            .findFirst()
                            .orElse(null);
            final Person person =
                    state.getPersons().stream()
                            .filter(each -> each.login().equals(login) && !each.revoked())
                            .findFirst()
                            .orElse(null);
            return address == null || member == null || person == null
                    ? null
                    : new Source(project, address, member, person);
        }
    }

    private final OrganizationForge organization;
    private final Source source;
    private final ProjectShowFetch fetch;

    ProjectShowSource(OrganizationForge organization, Source source, ProjectShowFetch fetch) {
        this.organization = organization;
        this.source = source;
        this.fetch = fetch;
    }

    static @Nullable ProjectShowSource start(
            AccountContext machine, OrgAccess.Opener opener, String project) throws IOException {
        try {
            return starting(machine, opener, project);
        } catch (IOException | RuntimeException ex) {
            CalledOff.passOn(ex);
            // Failure to obtain a speculative hint leaves the checked read in charge.
            return null;
        }
    }

    private static @Nullable ProjectShowSource starting(
            AccountContext machine, OrgAccess.Opener opener, String project) throws IOException {
        CalledOff.check();
        if (shut(machine)) return null;
        final OrganizationForge organization = OrganizationForge.stated(machine).orElse(null);
        if (organization == null) return null;
        final KeptStore.Checked kept =
                opener.open(machine, organization).store().lastChecked().orElse(null);
        if (kept == null || kept.checkedAt() == null) return null;
        final Source source =
                Source.of(project, OrgAccess.ownLogin(machine).orElse(null), kept.answers());
        if (source == null) return null;
        final String reached = OrgAccess.reached(organization.repository(), source.address());
        return new ProjectShowSource(
                organization,
                source,
                new ProjectShowFetch(
                        () -> {
                            // Again before any lease is opened: a vault may be shut by now.
                            if (shut(machine)
                                    || !Objects.equals(
                                            organization,
                                            OrganizationForge.stated(machine).orElse(null))) {
                                throw new IOException(
                                        "the early fetch no longer belongs to this account's settings");
                            }
                            final OrganizationAccess.Lending lending =
                                    OrganizationAccess.lent(machine);
                            final FetchAccess guarded =
                                    address -> {
                                        try {
                                            if (!reached.equals(address)
                                                    || shut(machine)
                                                    || !organization.equals(
                                                            OrganizationForge.stated(machine)
                                                                    .orElse(null))) {
                                                throw new IllegalStateException(
                                                        "the early fetch's credential scope changed");
                                            }
                                        } catch (IOException ex) {
                                            throw new java.io.UncheckedIOException(ex);
                                        }
                                        return askingNobody(
                                                VaultOpening.askingNobody(
                                                        () -> lending.lend(address)));
                                    };
                            return OrganizationKeeping.found()
                                    .projectFiles(
                                            machine.runner(),
                                            guarded.answeringWithin(lending.firstAnswer()),
                                            CommitSigning.agent(""),
                                            OrgAccess.projectFiles(machine))
                                    .fetch(reached);
                        }));
    }

    /** Whether lending would have to do without the vault, or a person would have to open it. */
    static boolean shut(AccountContext machine) {
        return machine.hasVault() && machine.openerWithoutMoving().isEmpty();
    }

    /** What git would ask a person for is left to the read after the check, one at a time. */
    static FetchAccess.Lease askingNobody(FetchAccess.Lease lease) {
        return new FetchAccess.Lease() {
            @Override
            public Map<String, String> environment() {
                final Map<String, String> environment = new HashMap<>(lease.environment());
                environment.putAll(UnattendedGit.environment());
                return environment;
            }

            @Override
            public List<String> arguments() {
                return lease.arguments();
            }

            @Override
            public Set<String> lent() {
                return lease.lent();
            }

            @Override
            public void close() {
                lease.close();
            }
        };
    }

    ProjectFiles.@Nullable Read read(
            AccountContext machine,
            OrganizationQuestions checked,
            @Nullable String login,
            List<OrganizationQuestions.SigningKey> keys)
            throws IOException {
        if (!organization.equals(OrganizationForge.stated(machine).orElse(null))
                || !source.equals(Source.of(source.project(), login, checked))) {
            close();
            return null;
        }
        return fetch.read(keys);
    }

    java.time.Instant began() {
        return fetch.began();
    }

    @Override
    public void close() throws IOException {
        fetch.close();
    }
}
