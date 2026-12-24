package org.fuin.porelo.build.api;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.contracts.adapter.admin.AddDeployKeyAnswer;
import org.fuin.porelo.contracts.adapter.admin.AddDeployKeyRequest;
import org.fuin.porelo.contracts.adapter.admin.AdminClient;
import org.fuin.porelo.contracts.adapter.admin.CreateRepositoryAnswer;
import org.fuin.porelo.contracts.adapter.admin.CreateRepositoryRequest;
import org.fuin.porelo.contracts.adapter.admin.DeployKeysAnswer;
import org.fuin.porelo.contracts.adapter.admin.DeployKeysRequest;
import org.fuin.porelo.contracts.adapter.admin.Operation;
import org.fuin.porelo.contracts.adapter.admin.RemoveDeployKeyRequest;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.http.ClientTracer;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * Porelo's side of {@link AdminProtocol}: one forge adapter executable, started on an owner-only
 * socket, handshaken, and asked to read a repository's deploy keys, to write them and to create
 * repositories.
 *
 * <p>Every write is sent once. A write whose answer never came, or whose connection broke with the
 * request out, is {@link ForgeAdminRefused.Reason#WRITE_OUTCOME_UNKNOWN}: the caller reads the
 * deploy keys before it decides, and never sends the write again blindly. The token is lent in a
 * call's request alone and is in no message.
 *
 * <p>A call that lends a token over plain http goes only to an address the {@link Lending} given at
 * the start holds for the whole call. Started without one it asks https and the forge's public API
 * alone, and refuses every plain http address with {@link LendingRefused} before anything is sent.
 */
public final class InstalledAdminWriter extends InstalledService {

    private static final String SERVICE = ForgeContracts.ADMIN.service();

    /**
     * Finds, starts and checks the installed adapter of a forge in the running account's catalog,
     * on a socket in a fresh owner-only directory removed at {@link #close()}.
     *
     * @param forge The adapter that must serve the forge, by name.
     * @param limits The factors its time limits follow.
     * @throws BuildReaderException When that adapter is not installed, is refused, serves no admin
     *     service or does not start.
     */
    public InstalledAdminWriter(final String forge, final LimitFactors limits) {
        super(SERVICE, forge, limits);
    }

    /**
     * Finds, starts and checks the installed adapter of a forge in a catalog, every time limit at
     * its default.
     *
     * @param forge The adapter that must serve the forge, by name.
     * @param catalog Where the installed adapters are found.
     * @param socket Where it creates its socket; owner-only, since every call may carry the token.
     * @throws BuildReaderException As {@link #InstalledAdminWriter(String, AdapterDirectory, Path,
     *     LimitFactors)}.
     */
    public InstalledAdminWriter(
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
     * @throws BuildReaderException When that adapter is not installed, is refused, serves no admin
     *     service or does not start.
     */
    public InstalledAdminWriter(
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
     * @throws BuildReaderException When that adapter is not installed, is refused, serves no admin
     *     service or does not start.
     */
    public InstalledAdminWriter(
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
    public InstalledAdminWriter(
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
    InstalledAdminWriter(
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
     * Reads a repository's deploy keys, every page.
     *
     * @param access The instance and the token.
     * @param repository The repository's address.
     * @return Its deploy keys.
     * @throws FunctionNotSupported When the adapter does not serve {@code deploy-keys}.
     * @throws ForgeAdminRefused When the forge would not answer.
     */
    public List<DeployKey> deployKeys(final ForgeAccess access, final String repository) {
        requireCall(ForgeContracts.ADMIN, Operation.DEPLOY_KEYS);
        final DeployKeysAnswer answer =
                lent(
                        access.api(),
                        plainHttp(repository),
                        access.token(),
                        false,
                        http ->
                                new AdminClient(http)
                                        .deployKeys(
                                                new DeployKeysRequest(
                                                        access.api(), access.token(), repository),
                                                callLimits()));
        try {
            return answer.keys().stream().map(ForgeMapper::deployKey).toList();
        } catch (IllegalArgumentException ex) {
            throw new BuildReaderException(forge() + " answered a deploy key that is none");
        }
    }

    /**
     * Adds a deploy key, or answers the same key already there; sent once.
     *
     * @param access The instance and the token.
     * @param repository The repository's address.
     * @param title The key's title.
     * @param key The public key.
     * @param readOnly Whether it may only read.
     * @return Its id, and whether this call added it.
     * @throws ForgeAdminRefused When the forge would not add it, or the outcome is unknown.
     */
    public DeployKeyAdded addDeployKey(
            final ForgeAccess access,
            final String repository,
            final String title,
            final String key,
            final boolean readOnly) {
        requireCall(ForgeContracts.ADMIN, Operation.ADD_DEPLOY_KEY);
        final AddDeployKeyAnswer answer =
                lent(
                        access.api(),
                        plainHttp(repository),
                        access.token(),
                        true,
                        http ->
                                new AdminClient(http)
                                        .addDeployKey(
                                                new AddDeployKeyRequest(
                                                        access.api(),
                                                        access.token(),
                                                        repository,
                                                        title,
                                                        key,
                                                        readOnly),
                                                callLimits()));
        try {
            return new DeployKeyAdded(answer.id(), answer.added());
        } catch (IllegalArgumentException ex) {
            throw new BuildReaderException(forge() + " answered an added key that is none");
        }
    }

    /**
     * Removes a deploy key by id; one already gone is done. Sent once.
     *
     * @param access The instance and the token.
     * @param repository The repository's address.
     * @param id The key's id, as {@link #deployKeys} gives it.
     * @throws ForgeAdminRefused When the forge would not remove it, or the outcome is unknown.
     */
    public void removeDeployKey(
            final ForgeAccess access, final String repository, final String id) {
        requireCall(ForgeContracts.ADMIN, Operation.REMOVE_DEPLOY_KEY);
        lent(
                access.api(),
                plainHttp(repository),
                access.token(),
                true,
                http ->
                        new AdminClient(http)
                                .removeDeployKey(
                                        new RemoveDeployKeyRequest(
                                                access.api(), access.token(), repository, id),
                                        callLimits()));
    }

    /**
     * Creates a repository in an organization, empty and private as asked, or answers the one
     * already there. Sent once.
     *
     * @param access The forge's API and the token, lent for this call.
     * @param organization The organization's name.
     * @param name The repository's name.
     * @param isPrivate Whether only those it is shared with may see it.
     * @return Its https address, and whether this call created it.
     * @throws FunctionNotSupported When the adapter does not serve {@code repository-create};
     *     nothing is sent.
     * @throws ForgeAdminRefused When the forge would not create it, or its outcome is unknown.
     * @throws BuildReaderException When the adapter failed, or answered no repository's address.
     */
    public RepositoryCreated createRepository(
            final ForgeAccess access,
            final String organization,
            final String name,
            final boolean isPrivate) {
        requireCall(ForgeContracts.ADMIN, Operation.CREATE_REPOSITORY);
        final CreateRepositoryAnswer answer =
                lent(
                        access.api(),
                        null,
                        access.token(),
                        true,
                        http ->
                                new AdminClient(http)
                                        .createRepository(
                                                new CreateRepositoryRequest(
                                                        access.api(),
                                                        access.token(),
                                                        organization,
                                                        name,
                                                        isPrivate),
                                                callLimits()));
        if (!AdapterText.isRepository(answer.url())) {
            throw new BuildReaderException(forge() + " answered a repository without its address");
        }
        return new RepositoryCreated(answer.url(), answer.created());
    }

    @Override
    protected RuntimeException outcomeUnknown() {
        return new ForgeAdminRefused(ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN);
    }

    @Override
    protected @Nullable RuntimeException contractRefusal(
            final String errorName, final Map<String, Object> said, final @Nullable String token) {
        final ForgeAdminRefused.Reason reason = ForgeAdminRefused.Reason.of(errorName);
        if (reason == null) {
            return null;
        }
        return reason == ForgeAdminRefused.Reason.RATE_LIMITED
                ? ForgeAdminRefused.rateLimited(InstalledBuildReader.retryAfter(said))
                : new ForgeAdminRefused(reason);
    }
}
