package org.fuin.porelo.build.api;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.contracts.adapter.directory.DirectoryClient;
import org.fuin.porelo.contracts.adapter.directory.HostKeysRequest;
import org.fuin.porelo.contracts.adapter.directory.InstallationRequest;
import org.fuin.porelo.contracts.adapter.directory.KeyKind;
import org.fuin.porelo.contracts.adapter.directory.KeysRequest;
import org.fuin.porelo.contracts.adapter.directory.MembershipRequest;
import org.fuin.porelo.contracts.adapter.directory.Operation;
import org.fuin.porelo.contracts.adapter.directory.ProfileAnswer;
import org.fuin.porelo.contracts.adapter.directory.ProfileRequest;
import org.fuin.porelo.contracts.adapter.directory.ReachAnswer;
import org.fuin.porelo.contracts.adapter.directory.ReachRequest;
import org.fuin.porelo.contracts.adapter.directory.ReachableAnswer;
import org.fuin.porelo.contracts.adapter.directory.ReachableRequest;
import org.fuin.porelo.contracts.adapter.directory.RepositoriesAnswer;
import org.fuin.porelo.contracts.adapter.directory.RepositoriesRequest;
import org.fuin.porelo.contracts.adapter.directory.RevisionRequest;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.http.ClientTracer;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * Porelo's side of {@link DirectoryProtocol}: one forge adapter executable, found as {@link
 * InstalledBuildReader#find} finds it, started on an owner-only socket, handshaken, and asked about
 * a forge instance's accounts, keys, organizations and repositories; nothing is changed.
 *
 * <p>An adapter that will not start, serves no directory, speaks another directory version, or
 * reads another forge than the one asked for is refused here, with its own name in the message,
 * before anything is asked of it. A function the describe leaves out is never sent. The token is
 * lent in a call's request alone and is in no message.
 *
 * <p>A call that lends a token over plain http goes only to an address the {@link Lending} given at
 * the start holds for the whole call. Started without one it asks https and the forge's public API
 * alone, and refuses every plain http address with {@link LendingRefused} before anything is sent.
 */
public final class InstalledDirectoryReader extends InstalledService {

    private static final String SERVICE = ForgeContracts.DIRECTORY.service();

    /**
     * Finds, starts and checks the installed adapter of a forge in the running account's catalog,
     * on a socket in a fresh owner-only directory removed at {@link #close()}.
     *
     * @param forge The adapter that must serve the forge, by name.
     * @param limits The factors its time limits follow.
     * @throws BuildReaderException When that adapter is not installed, is refused, serves no
     *     directory service or does not start.
     */
    public InstalledDirectoryReader(final String forge, final LimitFactors limits) {
        super(SERVICE, forge, limits);
    }

    /**
     * Finds, starts and checks the installed adapter of a forge in a catalog, every time limit at
     * its default.
     *
     * @param forge The adapter that must serve the forge, by name.
     * @param catalog Where the installed adapters are found.
     * @param socket Where it creates its socket; owner-only, since every call may carry the token.
     * @throws BuildReaderException As {@link #InstalledDirectoryReader(String, AdapterDirectory,
     *     Path, LimitFactors)}.
     */
    public InstalledDirectoryReader(
            final String forge, final AdapterDirectory catalog, final Path socket) {
        this(forge, catalog, socket, LimitFactors.DEFAULT);
    }

    /**
     * Finds, starts and checks the installed adapter of a forge in a catalog.
     *
     * @param forge The adapter that must serve the forge, by name.
     * @param catalog Where the installed adapters are found.
     * @param socket Where it creates its socket; owner-only.
     * @param limits The factors its time limits follow.
     * @throws BuildReaderException When that adapter is not installed, is refused, serves no
     *     directory service or does not start.
     */
    public InstalledDirectoryReader(
            final String forge,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits) {
        super(SERVICE, forge, catalog, socket, limits);
    }

    /**
     * Finds, starts and checks the installed adapter of a forge in a catalog, for an instance that
     * may be the host's own forge over plain http.
     *
     * @param forge The adapter that must serve the forge, by name.
     * @param catalog Where the installed adapters are found.
     * @param socket Where it creates its socket; owner-only, since every call may carry the token.
     * @param limits The factors its time limits follow.
     * @param lending What holds each address while a token is lent to it.
     * @throws BuildReaderException When that adapter is not installed, is refused, serves no
     *     directory service or does not start.
     */
    public InstalledDirectoryReader(
            final String forge,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits,
            final Lending lending) {
        Objects.requireNonNull(lending);
        super(SERVICE, forge, catalog, socket, limits, ForgeContracts.HELD, lending);
    }

    /**
     * Finds, starts and checks the installed adapter of a forge in a catalog, every call to it
     * traced.
     *
     * @param forge The adapter that must serve the forge, by name.
     * @param catalog Where the installed adapters are found.
     * @param socket Where it creates its socket; owner-only, since every call carries the token.
     * @param limits The factors its time limits follow.
     * @param tracer Asked at each call, and gives the trace the adapter's spans continue.
     * @param lending What holds each destination while its token is lent.
     * @throws BuildReaderException As without a tracer.
     */
    public InstalledDirectoryReader(
            final String forge,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits,
            final ClientTracer tracer,
            final Lending lending) {
        Objects.requireNonNull(lending);
        super(SERVICE, forge, catalog, socket, limits, tracer, lending);
    }

    /** Starts with the contracts held by the caller, used by contract compatibility tests. */
    InstalledDirectoryReader(
            final String forge,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits,
            final List<Contract> known) {
        super(SERVICE, forge, catalog, socket, limits, known, null);
    }

    /**
     * Returns the forge's adapter.
     *
     * @return Its name.
     */
    public String forge() {
        return implementation();
    }

    /**
     * Asks a person's public profile.
     *
     * @param access The instance and the token, if any.
     * @param login The login.
     * @return The profile.
     * @throws FunctionNotSupported When the adapter does not serve {@code profile}; nothing is
     *     sent.
     * @throws ForgeDirectoryRefused When the forge would not answer.
     * @throws BuildReaderException When the adapter failed or answered no profile.
     */
    public PersonProfile profile(final OptionalAccess access, final String login) {
        requireCall(ForgeContracts.DIRECTORY, Operation.PROFILE);

        final ProfileAnswer answer =
                lent(
                        access.api(),
                        null,
                        access.token(),
                        false,
                        http ->
                                new DirectoryClient(http)
                                        .profile(
                                                new ProfileRequest(
                                                        access.api(), access.token(), login),
                                                callLimits()));
        try {
            return new PersonProfile(answer.login(), answer.name(), answer.email());
        } catch (IllegalArgumentException ex) {
            throw new BuildReaderException(forge() + " answered no profile");
        }
    }

    /**
     * Asks a person's public Ed25519 keys of one kind.
     *
     * @param access The instance and the token, if any.
     * @param login The login.
     * @param kind Which keys.
     * @return Each as {@code ssh-ed25519 <base64>}.
     * @throws FunctionNotSupported When the adapter does not serve {@code keys}; for {@link
     *     DirectoryReader.KeyKind#SIGNING} on a forge that lists none, naming {@code keys:signing}.
     * @throws ForgeDirectoryRefused When the forge would not answer.
     */
    public List<String> keys(
            final OptionalAccess access, final String login, final DirectoryReader.KeyKind kind) {
        requireCall(ForgeContracts.DIRECTORY, Operation.KEYS);
        return lent(
                        access.api(),
                        null,
                        access.token(),
                        false,
                        http ->
                                new DirectoryClient(http)
                                        .keys(
                                                new KeysRequest(
                                                        access.api(),
                                                        access.token(),
                                                        login,
                                                        KeyKind.valueOf(kind.name())),
                                                callLimits()))
                .keys();
    }

    /**
     * Asks the SSH host keys the forge publishes for the host its repositories are reached at. No
     * token goes out.
     *
     * @param api The instance's address.
     * @return Each as {@code <type> <base64>}; empty when the forge publishes none.
     * @throws FunctionNotSupported When the adapter does not serve {@code host-keys}; nothing is
     *     sent.
     * @throws ForgeDirectoryRefused When the keys could not be read.
     */
    public List<String> hostKeys(final String api) {
        requireCall(ForgeContracts.DIRECTORY, Operation.HOST_KEYS);
        return lent(
                        api,
                        null,
                        null,
                        false,
                        http ->
                                new DirectoryClient(http)
                                        .hostKeys(new HostKeysRequest(api), callLimits()))
                .keys();
    }

    /**
     * Asks how a person stands in an organization.
     *
     * @param access The instance and the token.
     * @param organization The organization.
     * @param login The person; {@code null} for the account the token stands for.
     * @return Their role.
     * @throws ForgeDirectoryRefused When the forge would not answer.
     */
    public DirectoryReader.Role membership(
            final ForgeAccess access, final String organization, final @Nullable String login) {
        requireCall(ForgeContracts.DIRECTORY, Operation.MEMBERSHIP);
        return DirectoryReader.Role.valueOf(
                lent(
                                access.api(),
                                null,
                                access.token(),
                                false,
                                http ->
                                        new DirectoryClient(http)
                                                .membership(
                                                        new MembershipRequest(
                                                                access.api(),
                                                                access.token(),
                                                                organization,
                                                                login),
                                                        callLimits()))
                        .role()
                        .name());
    }

    /**
     * Asks how far the token reaches for each thing a move asks of it.
     *
     * @param access The instance and the token.
     * @param organization The organization.
     * @param repository The repository in it.
     * @return One entry per need, in the contract's order.
     * @throws ForgeDirectoryRefused When the forge would not answer.
     */
    public List<TokenReach> reach(
            final ForgeAccess access, final String organization, final String repository) {
        requireCall(ForgeContracts.DIRECTORY, Operation.REACH);
        final ReachAnswer answer =
                lent(
                        access.api(),
                        null,
                        access.token(),
                        false,
                        http ->
                                new DirectoryClient(http)
                                        .reach(
                                                new ReachRequest(
                                                        access.api(),
                                                        access.token(),
                                                        organization,
                                                        repository),
                                                callLimits()));
        final java.util.EnumMap<TokenReach.Need, TokenReach> byNeed =
                new java.util.EnumMap<>(TokenReach.Need.class);
        for (final org.fuin.porelo.contracts.adapter.directory.TokenReach entry : answer.reach()) {
            permission(entry.permission(), access.token());
            final TokenReach one = ForgeMapper.reach(entry);
            if (byNeed.put(one.need(), one) != null) {
                throw new BuildReaderException(
                        forge() + " answered the need " + one.need().wire() + " twice");
            }
        }
        if (byNeed.size() != TokenReach.Need.values().length) {
            throw new BuildReaderException(forge() + " answered no reach for every need");
        }
        // The contract's order, whatever order the adapter wrote them in.
        return List.copyOf(byNeed.values());
    }

    /**
     * Refuses a permission's name that may not be shown: one that is not one plain line, or holds
     * the lent token. An adapter's words are never passed on as they came.
     */
    private void permission(final String name, final String token) {
        if (!AdapterText.isPlain(name, AdapterText.MOST_FIELD)
                || !AdapterText.scrubbed(name, token).equals(name)) {
            throw new BuildReaderException(forge() + " answered a permission that is none");
        }
    }

    /**
     * Asks one page of an organization's repositories.
     *
     * @param access The instance and the token.
     * @param organization The organization.
     * @param cursor Where the page starts; {@code null} for the first.
     * @return The page.
     * @throws ForgeDirectoryRefused When the forge would not answer.
     */
    public RepositoryPage repositories(
            final ForgeAccess access, final String organization, final @Nullable String cursor) {
        requireCall(ForgeContracts.DIRECTORY, Operation.REPOSITORIES);
        final RepositoriesAnswer answer =
                lent(
                        access.api(),
                        null,
                        access.token(),
                        false,
                        http ->
                                new DirectoryClient(http)
                                        .repositories(
                                                new RepositoriesRequest(
                                                        access.api(),
                                                        access.token(),
                                                        organization,
                                                        cursor),
                                                callLimits()));
        try {
            return new RepositoryPage(
                    answer.repositories().stream().map(ForgeMapper::repository).toList(),
                    answer.cursor());
        } catch (IllegalArgumentException ex) {
            throw new BuildReaderException(forge() + " answered a repository page that is none");
        }
    }

    /**
     * Asks whether an installation token sees at least one repository.
     *
     * @param access The instance and the installation token.
     * @return Whether it sees one.
     * @throws ForgeDirectoryRefused When the forge would not answer.
     */
    public boolean installation(final ForgeAccess access) {
        requireCall(ForgeContracts.DIRECTORY, Operation.INSTALLATION);
        return lent(
                        access.api(),
                        null,
                        access.token(),
                        false,
                        http ->
                                new DirectoryClient(http)
                                        .installation(
                                                new InstallationRequest(
                                                        access.api(), access.token()),
                                                callLimits()))
                .seesRepositories();
    }

    /**
     * Asks the newest commit of a repository's default branch.
     *
     * @param access The instance and the token.
     * @param repository The repository's https or ssh address.
     * @return A full commit id; {@code null} for an empty repository only.
     * @throws ForgeDirectoryRefused When the forge would not answer, the repository included when
     *     it cannot be read.
     */
    public @Nullable String revision(final ForgeAccess access, final String repository) {
        requireCall(ForgeContracts.DIRECTORY, Operation.REVISION);
        final String commit =
                lent(
                                access.api(),
                                plainHttp(repository),
                                access.token(),
                                false,
                                http ->
                                        new DirectoryClient(http)
                                                .revision(
                                                        new RevisionRequest(
                                                                access.api(),
                                                                access.token(),
                                                                repository),
                                                        callLimits()))
                        .commit();
        if (commit != null && !commit.matches("[0-9a-f]{40}|[0-9a-f]{64}")) {
            throw new BuildReaderException(forge() + " answered a commit that is none");
        }
        return commit;
    }

    /**
     * Asks one page of the repositories the token's account reaches. A page may hold none and still
     * name the next one.
     *
     * @param access The instance and the token.
     * @param search What a full name must hold, case ignored; {@code null} for every repository.
     * @param cursor Where the page starts; {@code null} for the first.
     * @return The page.
     * @throws ForgeDirectoryRefused When the forge would not answer.
     */
    public ReachablePage reachable(
            final ForgeAccess access,
            final @Nullable String search,
            final @Nullable String cursor) {
        requireCall(ForgeContracts.DIRECTORY, Operation.REACHABLE);
        final ReachableAnswer answer =
                lent(
                        access.api(),
                        null,
                        access.token(),
                        false,
                        http ->
                                new DirectoryClient(http)
                                        .reachable(
                                                new ReachableRequest(
                                                        access.api(),
                                                        access.token(),
                                                        search,
                                                        cursor),
                                                callLimits()));
        try {
            for (final org.fuin.porelo.contracts.adapter.directory.ReachableRepository row :
                    answer.repositories()) {
                checked(row, access.token());
            }
            checked(
                    answer.cursor(),
                    access.token(),
                    text -> AdapterText.isPlain(text, AdapterText.MOST_CURSOR));
            return new ReachablePage(
                    answer.repositories().stream().map(ForgeMapper::reachable).toList(),
                    answer.cursor());
        } catch (IllegalArgumentException ex) {
            throw new BuildReaderException(forge() + " answered a repository page that is none");
        }
    }

    /** Checks one row: a person chooses by it, and git is later given its address. */
    private static void checked(
            final org.fuin.porelo.contracts.adapter.directory.ReachableRepository row,
            final String token) {
        final java.util.function.Predicate<String> plain =
                text -> AdapterText.isPlain(text, AdapterText.MOST_ADDRESS);
        checked(row.fullName(), token, plain);
        checked(row.https(), token, ReviewAddress::isRepository);
        checked(row.ssh(), token, text -> plain.test(text) && !text.startsWith("-"));
        checked(row.defaultBranch(), token, AdapterText::isBranch);
    }

    /**
     * Refuses a text that breaks its rule or holds the lent token; one the adapter left out is
     * taken.
     */
    private static void checked(
            final @Nullable String text,
            final String token,
            final java.util.function.Predicate<String> rule) {
        if (text != null && (!rule.test(text) || !AdapterText.scrubbed(text, token).equals(text))) {
            throw new IllegalArgumentException("a text is none the contract takes");
        }
    }

    @Override
    protected RuntimeException outcomeUnknown() {
        throw new IllegalStateException("A directory call writes nothing");
    }

    @Override
    protected @Nullable RuntimeException contractRefusal(
            final String errorName, final Map<String, Object> said, final @Nullable String token) {
        for (final ForgeDirectoryRefused.Reason reason : ForgeDirectoryRefused.Reason.values()) {
            if (reason.wire().equals(errorName)) {
                return reason == ForgeDirectoryRefused.Reason.RATE_LIMITED
                        ? ForgeDirectoryRefused.rateLimited(InstalledBuildReader.retryAfter(said))
                        : new ForgeDirectoryRefused(reason);
            }
        }
        return null;
    }
}
