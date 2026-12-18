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
 * Porelo's side of {@link DirectoryProtocol#INTERFACE}: one forge adapter executable, found as
 * {@link InstalledBuildReader#find} finds it, started on an owner-only socket, handshaken, and
 * asked about a forge instance's accounts, keys, organizations and repositories; nothing is
 * changed.
 *
 * <p>An adapter that will not start, serves no directory, speaks another directory version, or
 * reads another forge than the one asked for is refused here, with its own name in the message,
 * before anything is asked of it. A function the describe leaves out is never sent. The token is
 * lent in a call's parameters alone and is in no message.
 */
public final class InstalledDirectoryReader extends InstalledService {

    private static final String SERVICE = ForgeContracts.DIRECTORY.name();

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

    /** Starts with the contracts held by the caller, used by contract compatibility tests. */
    InstalledDirectoryReader(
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
        final String method = requireCall(ForgeContracts.DIRECTORY, "Profile");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("login", login);
        final Map<String, Object> answer = call(method, parameters, access.token(), false);
        try {
            return new PersonProfile(
                    String.valueOf(answer.getOrDefault("login", "")),
                    text(answer.get("name")),
                    text(answer.get("email")));
        } catch (IllegalArgumentException ex) {
            throw new BuildReaderException(forge() + " answered no profile", ex);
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
        final String method = requireCall(ForgeContracts.DIRECTORY, "Keys");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("login", login);
        parameters.put("kind", kind.wire());
        return strings(call(method, parameters, access.token(), false), "keys");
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
        final String method = requireCall(ForgeContracts.DIRECTORY, "Membership");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("organization", organization);
        if (login != null) {
            parameters.put("login", login);
        }
        final Object role = call(method, parameters, access.token(), false).get("role");
        for (final DirectoryReader.Role each : DirectoryReader.Role.values()) {
            if (each.wire().equals(role)) {
                return each;
            }
        }
        throw new BuildReaderException(forge() + " answered a role that is none");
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
        final String method = requireCall(ForgeContracts.DIRECTORY, "Reach");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("organization", organization);
        parameters.put("repository", repository);
        final Object answered = call(method, parameters, access.token(), false).get("reach");
        if (!(answered instanceof List<?> entries)) {
            throw new BuildReaderException(forge() + " answered no reach");
        }
        final java.util.EnumMap<TokenReach.Need, TokenReach> byNeed =
                new java.util.EnumMap<>(TokenReach.Need.class);
        for (final Object entry : entries) {
            if (!(entry instanceof Map<?, ?> fields)) {
                throw new BuildReaderException(forge() + " answered a reach entry that is none");
            }
            final TokenReach.Need need = named(TokenReach.Need.class, fields.get("need"));
            final TokenReach one =
                    new TokenReach(
                            need,
                            permission(fields.get("permission"), access.token()),
                            named(TokenReach.State.class, fields.get("state")));
            if (byNeed.put(need, one) != null) {
                throw new BuildReaderException(
                        forge() + " answered the need " + need.wire() + " twice");
            }
        }
        if (byNeed.size() != TokenReach.Need.values().length) {
            throw new BuildReaderException(forge() + " answered no reach for every need");
        }
        // The contract's order, whatever order the adapter wrote them in.
        final List<TokenReach> reach = new ArrayList<>(byNeed.values());
        return List.copyOf(reach);
    }

    /**
     * Reads a permission's name as it may be shown: text of one plain line that does not hold the
     * lent token. An adapter's words are never passed on as they came.
     */
    private String permission(final @Nullable Object name, final @Nullable String token) {
        if (!(name instanceof String text)
                || !AdapterText.isPlain(text, AdapterText.MOST_FIELD)
                || !AdapterText.scrubbed(text, token).equals(text)) {
            throw new BuildReaderException(forge() + " answered a permission that is none");
        }
        return text;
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
        final String method = requireCall(ForgeContracts.DIRECTORY, "Repositories");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("organization", organization);
        if (cursor != null) {
            parameters.put("cursor", cursor);
        }
        final Map<String, Object> answer = call(method, parameters, access.token(), false);
        if (!(answer.get("repositories") instanceof List<?> rows)) {
            throw new BuildReaderException(forge() + " answered no repositories");
        }
        final List<Repository> repositories = new ArrayList<>();
        try {
            for (final Object row : rows) {
                if (!(row instanceof Map<?, ?> fields)) {
                    throw new IllegalArgumentException("a repository is none");
                }
                repositories.add(
                        new Repository(
                                String.valueOf(fields.get("name")),
                                text(fields.get("originalUrl"))));
            }
            return new RepositoryPage(repositories, text(answer.get("cursor")));
        } catch (IllegalArgumentException ex) {
            throw new BuildReaderException(
                    forge() + " answered a repository page that is none", ex);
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
        final String method = requireCall(ForgeContracts.DIRECTORY, "Installation");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        return Boolean.TRUE.equals(
                call(method, parameters, access.token(), false).get("seesRepositories"));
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
        final String method = requireCall(ForgeContracts.DIRECTORY, "Revision");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("repository", repository);
        final Object commit = call(method, parameters, access.token(), false).get("commit");
        if (commit == null) {
            return null;
        }
        if (!(commit instanceof String text) || !text.matches("[0-9a-f]{40}|[0-9a-f]{64}")) {
            throw new BuildReaderException(forge() + " answered a commit that is none");
        }
        return text;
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
        final String method = requireCall(ForgeContracts.DIRECTORY, "Reachable");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        if (search != null) {
            parameters.put("search", search);
        }
        if (cursor != null) {
            parameters.put("cursor", cursor);
        }
        final Map<String, Object> answer = call(method, parameters, access.token(), false);
        if (!(answer.get("repositories") instanceof List<?> rows)) {
            throw new BuildReaderException(forge() + " answered no repositories");
        }
        final List<ReachableRepository> repositories = new ArrayList<>();
        try {
            for (final Object row : rows) {
                repositories.add(reachable(row, access.token()));
            }
            return new ReachablePage(
                    repositories,
                    said(
                            answer.get("cursor"),
                            access.token(),
                            text -> AdapterText.isPlain(text, AdapterText.MOST_CURSOR)));
        } catch (IllegalArgumentException ex) {
            throw new BuildReaderException(
                    forge() + " answered a repository page that is none", ex);
        }
    }

    /** Reads one row: a person chooses by it, and git is later given its address. */
    private static ReachableRepository reachable(final Object row, final @Nullable String token) {
        final java.util.function.Predicate<String> plain =
                text -> AdapterText.isPlain(text, AdapterText.MOST_ADDRESS);
        if (!(row instanceof Map<?, ?> fields)
                || !(fields.get("private") instanceof Boolean isPrivate)
                || fields.get("push") != null && !(fields.get("push") instanceof Boolean)) {
            throw new IllegalArgumentException("a repository is none");
        }
        final String fullName = said(fields.get("fullName"), token, plain);
        final String https = said(fields.get("https"), token, ReviewAddress::isRepository);
        if (fullName == null || https == null) {
            throw new IllegalArgumentException("a repository without a name or an address");
        }
        return new ReachableRepository(
                fullName,
                https,
                said(fields.get("ssh"), token, text -> plain.test(text) && !text.startsWith("-")),
                said(fields.get("defaultBranch"), token, AdapterText::isBranch),
                isPrivate.booleanValue(),
                (Boolean) fields.get("push"));
    }

    /**
     * Reads a text an adapter may leave out. One that is there and is no text, breaks its rule or
     * holds the lent token is refused, never taken for one left out: a cursor of another type would
     * otherwise end a listing early.
     */
    private static @Nullable String said(
            final @Nullable Object value,
            final @Nullable String token,
            final java.util.function.Predicate<String> rule) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof String text)
                || !rule.test(text)
                || !AdapterText.scrubbed(text, token).equals(text)) {
            throw new IllegalArgumentException("a text is none the contract takes");
        }
        return text;
    }

    @Override
    protected RuntimeException outcomeUnknown() {
        throw new IllegalStateException("A directory call writes nothing");
    }

    @Override
    protected @Nullable RuntimeException contractRefusal(
            final String errorName, final Map<String, Object> said, final @Nullable String token) {
        for (final ForgeDirectoryRefused.Reason reason : ForgeDirectoryRefused.Reason.values()) {
            if (DirectoryProtocol.error(reason).equals(errorName)) {
                return reason == ForgeDirectoryRefused.Reason.RATE_LIMITED
                        ? ForgeDirectoryRefused.rateLimited(InstalledBuildReader.retryAfter(said))
                        : new ForgeDirectoryRefused(reason);
            }
        }
        return null;
    }

    private List<String> strings(final Map<String, Object> answer, final String field) {
        if (!(answer.get(field) instanceof List<?> items)) {
            throw new BuildReaderException(forge() + " answered no " + field);
        }
        final List<String> texts = new ArrayList<>();
        for (final Object item : items) {
            if (!(item instanceof String text)) {
                throw new BuildReaderException(
                        forge() + " answered a " + field + " entry that is none");
            }
            texts.add(text);
        }
        return List.copyOf(texts);
    }

    private <E extends Enum<E>> E named(final Class<E> type, final @Nullable Object wire) {
        for (final E constant : type.getEnumConstants()) {
            if (constant.name().equalsIgnoreCase(String.valueOf(wire))) {
                return constant;
            }
        }
        throw new BuildReaderException(
                forge() + " answered a " + type.getSimpleName() + " that is none");
    }

    private static @Nullable String text(final @Nullable Object value) {
        return value instanceof String text ? text : null;
    }
}
