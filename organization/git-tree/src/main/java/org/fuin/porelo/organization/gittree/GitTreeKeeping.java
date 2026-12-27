package org.fuin.porelo.organization.gittree;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.organization.IdentitySource;
import org.fuin.porelo.organization.OfflineOrganization;
import org.fuin.porelo.organization.Organization;
import org.fuin.porelo.organization.OrganizationQuestions.SigningKey;
import org.fuin.porelo.organization.OrganizationWrites;
import org.fuin.porelo.organization.access.CommitSigning;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.organization.access.KeptStore;
import org.fuin.porelo.organization.access.OrganizationKeeping;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.fuin.porelo.organization.access.Proposals;
import org.fuin.porelo.organization.access.RepositoryState;
import org.fuin.porelo.organization.access.RepositoryVerdict;
import org.jspecify.annotations.Nullable;

/**
 * The organization kept in one Git repository, as the program finds it on its class path. It opens
 * this adapter's parts and nothing else: no forge client and no request of its own.
 */
public final class GitTreeKeeping implements OrganizationKeeping {

    /** Constructor, for the service loader. */
    public GitTreeKeeping() {
        // Holds nothing: every part is opened afresh.
    }

    @Override
    public void requirePrograms(final CommandRunner runner) {
        TreeRepository.requirePrograms(runner);
    }

    @Override
    public KeptStore open(
            final CommandRunner runner, final String repository, final FetchAccess access) {
        return GitTreeStore.open(runner, repository, access);
    }

    @Override
    public KeptStore open(
            final CommandRunner runner,
            final String repository,
            final FetchAccess access,
            final Path state) {
        return GitTreeStore.open(runner, repository, access, state);
    }

    @Override
    public OrganizationWrites writes(
            final CommandRunner runner,
            final String address,
            final String organization,
            final FetchAccess access,
            final IdentitySource identities,
            final CommitSigning signing) {
        return new GitTreeWrites(runner, address, organization, access, identities, signing);
    }

    @Override
    public RepositoryState repositoryState(
            final String address, final CommandRunner runner, final FetchAccess access)
            throws IOException {
        return GitTreeWrites.repositoryState(address, runner, access);
    }

    @Override
    public OfflineOrganization offline(final KeptStore store, final IdentitySource identities) {
        if (!(store instanceof GitTreeStore tree)) {
            throw new IllegalArgumentException("the store was not opened by this adapter");
        }
        return new GitTreeOffline(tree, identities);
    }

    @Override
    public Proposals proposals(
            final CommandRunner runner,
            final String address,
            final String organization,
            final FetchAccess access,
            final IdentitySource identities,
            final CommitSigning signing,
            final Proposals.Forge forge,
            final Clock clock) {
        return new CardProposals(
                runner, address, organization, access, identities, signing, forge, clock);
    }

    @Override
    public ProjectFiles projectFiles(
            final CommandRunner runner,
            final FetchAccess access,
            final CommitSigning signing,
            final Path memory) {
        return new ProjectFile(runner, access, signing, memory);
    }

    @Override
    public ProjectFiles.Read standing(
            final CommandRunner runner, final Path repository, final List<SigningKey> keys)
            throws IOException {
        return ProjectFile.standing(runner, repository, keys);
    }

    @Override
    public String checkoutOrigin(final CommandRunner runner, final Path checkout)
            throws IOException {
        return ProjectFile.checkoutOrigin(runner, checkout);
    }

    @Override
    public String checkoutMain(final CommandRunner runner, final Path checkout) throws IOException {
        return ProjectFile.checkoutMain(runner, checkout);
    }

    @Override
    public RepositoryVerdict judgeStanding(
            final Path repository,
            final CommandRunner runner,
            final String branch,
            final String path,
            final @Nullable String lastTaken,
            final List<SigningKey> keys)
            throws IOException {
        return RepositoryFileJudge.judgeStanding(repository, runner, branch, path, lastTaken, keys);
    }

    @Override
    public List<Map<String, Object>> services(final Organization.Card card) {
        return TreeServices.of(card);
    }
}
