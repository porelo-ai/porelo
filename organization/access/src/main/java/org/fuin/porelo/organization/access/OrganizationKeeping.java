package org.fuin.porelo.organization.access;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.organization.IdentitySource;
import org.fuin.porelo.organization.OfflineOrganization;
import org.fuin.porelo.organization.Organization;
import org.fuin.porelo.organization.OrganizationQuestions.SigningKey;
import org.fuin.porelo.organization.OrganizationWrites;
import org.jspecify.annotations.Nullable;

/**
 * How the organization is kept, as the program was composed: the one adapter on its class path,
 * which opens the parts an area asks. An area never names the adapter; it asks {@link #found()}.
 *
 * <p>Whoever controls the class path controls this adapter, and with it the path every credential
 * lent here takes. In the native binary the class path is fixed when the binary is built.
 */
public interface OrganizationKeeping {

    /**
     * Returns the one adapter the program was composed with, found by {@link ServiceLoader} as
     * agents are. There is no default and no fallback.
     *
     * @return It.
     * @throws IllegalStateException When there is none, or more than one, naming those found.
     */
    static OrganizationKeeping found() {
        return FoundKeeping.only();
    }

    /**
     * Returns the one adapter among those given, as {@link #found()} does with those on the class
     * path.
     *
     * @param providers The adapters.
     * @return The one.
     * @throws IllegalStateException When there is none, or more than one, naming those given.
     */
    static OrganizationKeeping one(final List<OrganizationKeeping> providers) {
        return FoundKeeping.exactlyOne(providers);
    }

    /**
     * Refuses a computer without the programs this adapter reads the organization with. Asked
     * before anything else is started for a read, such as a forge's adapter.
     *
     * @param runner How the adapter's tools run.
     * @throws org.fuin.porelo.organization.OrganizationQuestions.Refused {@code git-missing},
     *     naming what to install.
     */
    void requirePrograms(CommandRunner runner);

    /**
     * Opens the organization the repository address names.
     *
     * @param runner How the adapter's tools run.
     * @param repository The address.
     * @param access What a fetch may use.
     * @return The store, keeping no trust record.
     */
    KeptStore open(CommandRunner runner, String repository, FetchAccess access);

    /**
     * Opens the organization the repository address names, keeping a trust record.
     *
     * @param runner How the adapter's tools run.
     * @param repository The address.
     * @param access What a fetch may use.
     * @param state The directory of the trust record.
     * @return The store.
     */
    KeptStore open(CommandRunner runner, String repository, FetchAccess access, Path state);

    /**
     * Opens the writes to the organization the address names.
     *
     * @param runner How the adapter's tools run.
     * @param address The address.
     * @param organization The forge's organization.
     * @param access What a fetch and a push may use.
     * @param identities Who says whose keys are whose.
     * @param signing Whose agent signs a change.
     * @return The writes.
     */
    OrganizationWrites writes(
            CommandRunner runner,
            String address,
            String organization,
            FetchAccess access,
            IdentitySource identities,
            CommitSigning signing);

    /**
     * Asks what a repository holds by the call a founding makes, writing nothing.
     *
     * @param address Where the repository is.
     * @param runner How the adapter's tools run.
     * @param access What the asking may use.
     * @return What it holds.
     * @throws IOException When it cannot be asked.
     */
    RepositoryState repositoryState(String address, CommandRunner runner, FetchAccess access)
            throws IOException;

    /**
     * Opens the checks a host makes of a store it opened here.
     *
     * @param store A store this adapter opened.
     * @param identities Who says whose keys are whose.
     * @return The checks.
     * @throws IllegalArgumentException When the store is not one this adapter opened.
     */
    OfflineOrganization offline(KeptStore store, IdentitySource identities);

    /**
     * Opens the proposals of first cards.
     *
     * @param runner How the adapter's tools run.
     * @param address The organization's address.
     * @param organization The forge's organization.
     * @param access What a fetch and a push may use.
     * @param identities Who says whose keys are whose.
     * @param signing Whose agent signs a change.
     * @param forge What the forge alone knows.
     * @param clock The clock.
     * @return The proposals.
     */
    Proposals proposals(
            CommandRunner runner,
            String address,
            String organization,
            FetchAccess access,
            IdentitySource identities,
            CommitSigning signing,
            Proposals.Forge forge,
            Clock clock);

    /**
     * Opens projects' files.
     *
     * @param runner How the adapter's tools run.
     * @param access What a fetch and a push may use.
     * @param signing Whose agent signs a change; a read signs nothing.
     * @param memory The directory of this machine's state that keeps what it accepted.
     * @return The files.
     */
    ProjectFiles projectFiles(
            CommandRunner runner, FetchAccess access, CommitSigning signing, Path memory);

    /**
     * Reads a project's file in a repository already on this machine, with no network and no
     * memory.
     *
     * @param runner How the adapter's tools run.
     * @param repository The repository, a bare copy another account may own.
     * @param keys The project's signing keys.
     * @return What was found.
     * @throws IOException When something unexpected happened.
     */
    ProjectFiles.Read standing(CommandRunner runner, Path repository, List<SigningKey> keys)
            throws IOException;

    /**
     * Returns the address the {@code origin} of a checkout a person keeps names.
     *
     * @param runner How the adapter's tools run.
     * @param checkout The checkout's top directory.
     * @return It, or "" when it names none.
     * @throws IOException When it is no checkout or has no main.
     */
    String checkoutOrigin(CommandRunner runner, Path checkout) throws IOException;

    /**
     * Returns where the {@code main} of a checkout a person keeps stands.
     *
     * @param runner How the adapter's tools run.
     * @param checkout The checkout's top directory.
     * @return Its revision.
     * @throws IOException When it is no checkout or has no main.
     */
    String checkoutMain(CommandRunner runner, Path checkout) throws IOException;

    /**
     * Judges a file in a repository on this machine, read where it stands.
     *
     * @param repository The repository's own directory, a mirror.
     * @param runner How the adapter's tools run.
     * @param branch Its default branch, or the commit it stood at.
     * @param path The file at the repository's top.
     * @param lastTaken The last change this machine took, or {@code null} for its first read.
     * @param keys The project's signing keys.
     * @return What may be taken, or the first refusal.
     * @throws IOException When the history cannot be read or judged.
     */
    RepositoryVerdict judgeStanding(
            Path repository,
            CommandRunner runner,
            String branch,
            String path,
            @Nullable String lastTaken,
            List<SigningKey> keys)
            throws IOException;

    /**
     * Returns the services a host's card names, as an answer shows them.
     *
     * @param card The host's card.
     * @return One row of name, port and what it opens for each service, in the card's order.
     */
    List<Map<String, Object>> services(Organization.Card card);
}
