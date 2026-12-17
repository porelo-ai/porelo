package org.fuin.porelo.build.api;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.jspecify.annotations.Nullable;

/**
 * Porelo's side of {@link AdminProtocol#INTERFACE}: one forge adapter executable, started on an
 * owner-only socket, handshaken, and asked to read a repository's deploy keys, to write them and to
 * create repositories.
 *
 * <p>Every write is sent once. A write whose answer never came, or whose connection broke with the
 * request out, is {@link ForgeAdminRefused.Reason#WRITE_OUTCOME_UNKNOWN}: the caller reads the
 * deploy keys before it decides, and never sends the write again blindly. The token is lent in a
 * call's parameters alone and is in no message.
 */
public final class InstalledAdminWriter extends InstalledService {

    private static final String SERVICE = ForgeContracts.ADMIN.name();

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

    /** Starts with the contracts held by the caller, used by contract compatibility tests. */
    InstalledAdminWriter(
            final String forge,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits,
            final List<ServiceContract> known) {
        super(SERVICE, forge, catalog, socket, limits, known);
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
        final String method = requireCall(ForgeContracts.ADMIN, "DeployKeys");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("repository", repository);
        final Map<String, Object> answer = call(method, parameters, access.token(), false);
        if (!(answer.get("keys") instanceof List<?> rows)) {
            throw new BuildReaderException(forge() + " answered no deploy keys");
        }
        final List<DeployKey> keys = new ArrayList<>();
        try {
            for (final Object row : rows) {
                if (!(row instanceof Map<?, ?> fields)) {
                    throw new IllegalArgumentException("a deploy key is none");
                }
                keys.add(
                        new DeployKey(
                                text(fields.get("id")),
                                text(fields.get("title")),
                                text(fields.get("key")),
                                Boolean.TRUE.equals(fields.get("readOnly"))));
            }
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new BuildReaderException(forge() + " answered a deploy key that is none", ex);
        }
        return List.copyOf(keys);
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
        final String method = requireCall(ForgeContracts.ADMIN, "AddDeployKey");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("repository", repository);
        parameters.put("title", title);
        parameters.put("key", key);
        parameters.put("readOnly", Boolean.valueOf(readOnly));
        final Map<String, Object> answer = call(method, parameters, access.token(), true);
        try {
            return new DeployKeyAdded(
                    text(answer.get("id")), Boolean.TRUE.equals(answer.get("added")));
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new BuildReaderException(forge() + " answered an added key that is none", ex);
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
        final String method = requireCall(ForgeContracts.ADMIN, "RemoveDeployKey");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("repository", repository);
        parameters.put("id", id);
        call(method, parameters, access.token(), true);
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
        final String method = requireCall(ForgeContracts.ADMIN, "CreateRepository");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("organization", organization);
        parameters.put("name", name);
        parameters.put("private", Boolean.valueOf(isPrivate));
        final Map<String, Object> answer = call(method, parameters, access.token(), true);
        if (!(answer.get("url") instanceof String url)
                || !AdapterText.isRepository(url)
                || !(answer.get("created") instanceof Boolean created)) {
            throw new BuildReaderException(forge() + " answered a repository without its address");
        }
        return new RepositoryCreated(url, created.booleanValue());
    }

    /** A member that must be a text: a number, a missing member or any other shape is none. */
    private static String text(final @Nullable Object member) {
        if (!(member instanceof String text)) {
            throw new IllegalArgumentException("a member is no text");
        }
        return text;
    }

    @Override
    protected RuntimeException outcomeUnknown() {
        return new ForgeAdminRefused(ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN);
    }

    @Override
    protected @Nullable RuntimeException contractRefusal(
            final String errorName, final Map<String, Object> said, final @Nullable String token) {
        for (final ForgeAdminRefused.Reason reason : ForgeAdminRefused.Reason.values()) {
            if (AdminProtocol.error(reason).equals(errorName)) {
                return reason == ForgeAdminRefused.Reason.RATE_LIMITED
                        ? ForgeAdminRefused.rateLimited(InstalledBuildReader.retryAfter(said))
                        : new ForgeAdminRefused(reason);
            }
        }
        return null;
    }
}
