package org.fuin.porelo.app.model;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.app.account.VaultNames;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskHistory;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;
import org.jspecify.annotations.Nullable;

/**
 * A task's own two tokens, kept in the vault so the task survives a reboot.
 *
 * <p><strong>Why they have to survive.</strong> A container's environment is fixed when it is
 * created, and it holds both: the gate token its pushes authenticate with, and the phantom provider
 * token its credential proxy swaps for the real key. A task brought back after a reboot has to be
 * given the same two, or every push and every model call fails as a bad credential. They used to
 * live only in the runtime directory, which a reboot wipes.
 *
 * <p><strong>In the vault, not beside it</strong> - decided: no push or provider credential lies on
 * disk outside the vault, at the cost that the first start after a reboot needs the vault unlocked,
 * which the credential proxy needs anyway.
 *
 * <p><strong>Hidden, in a namespace of their own.</strong> They are not credentials a person put
 * there, so every listing and every choice of credential leaves out names starting with {@link
 * #PREFIX}, and a person cannot put or remove one by hand. They go when the task is removed;
 * entries of a task that no longer exists are pruned whenever they are next written.
 */
public final class TaskSecrets {

    /** Where a task's own entries are, in the vault's name space. */
    public static final String PREFIX = VaultNames.TASK_PREFIX;

    /**
     * Where an account's grants are - the refresh token a person granted once for a service -
     * hidden like a task's entries: they are not something a person put there, and no task may be
     * pointed at one.
     */
    public static final String GRANT_PREFIX = VaultNames.GRANT_PREFIX;

    /**
     * Where the client secret accompanying a renewable sign-in is kept, hidden like its refresh
     * token so no listing or task can reach it.
     */
    public static final String CLIENT_SECRET_PREFIX = VaultNames.CLIENT_SECRET_PREFIX;

    /**
     * Where what a transport handed back is - the account's, a project's, a task's secrets for its
     * conversation - hidden like a task's entries: no person put them there, and no task may be
     * pointed at one.
     */
    public static final String TRANSPORT_PREFIX = VaultNames.TRANSPORT_PREFIX;

    /** The gate token's entry, after the task's container name. */
    static final String GATE = "/gate-token";

    /** The phantom provider token's entry, after the task's container name. */
    public static final String PROVIDER = "/provider-token";

    /** The package repositories' token's entry, after the task's container name. */
    static final String REPOSITORIES = "/repository-token";

    /**
     * What a task keeps: each token may be absent - a task without a gate, without a provider, or
     * whose broker serves no package repository.
     *
     * @param gate The gate token, or {@code null}.
     * @param provider The phantom provider token, or {@code null}.
     * @param routes The phantom token of each further credential, by its name.
     * @param repositories The token in the addresses of its package repositories, or {@code null}.
     */
    public record Tokens(
            @Nullable String gate,
            @Nullable String provider,
            Map<String, String> routes,
            @Nullable String repositories) {
        /** Without what it holds, as a line must never carry that. */
        @Override
        public String toString() {
            return "Tokens[routes=" + routes.keySet() + "]";
        }

        /**
         * Tokens of a task that holds only its agent's credential, the shape before a task held
         * more.
         *
         * @param gate The gate's token, or {@code null}.
         * @param provider The proxy's token, or {@code null}.
         */
        public Tokens(@Nullable String gate, @Nullable String provider) {
            this(gate, provider, Map.of());
        }

        /**
         * Tokens of a task whose broker serves no package repository.
         *
         * @param gate The gate's token, or {@code null}.
         * @param provider The proxy's token, or {@code null}.
         * @param routes The token of each further credential, by its name.
         */
        public Tokens(
                @Nullable String gate, @Nullable String provider, Map<String, String> routes) {
            this(gate, provider, routes, null);
        }
    }

    /** The task's own signing key's seed, after the task's container name. */
    static final String SIGNING_KEY = "/signing-key";

    /** The certificate its starting person's key gave the task's key. */
    static final String CERTIFICATE = "/certificate";

    /** The forge token a host made for the task, which only its gate uses. */
    static final String FORGE = "/forge-token";

    /**
     * A task's own key, which only the host holds, and its certificate.
     *
     * @param seed The Ed25519 seed, base64.
     * @param certificate The certificate line.
     */
    public record Signing(String seed, String certificate) {

        @Override
        public String toString() {
            return "Signing[certificate=" + certificate + "]";
        }
    }

    /** Where the tokens of a task's other credentials are kept, below its own name. */
    static final String ROUTE = "/route/";

    /**
     * The directory in a task's runtime directory the proxy writes its other credentials' tokens
     * to.
     */
    public static final String ROUTES_DIRECTORY = "routes";

    private final PoreloContext context;

    /**
     * Constructor.
     *
     * @param context Where the vault comes from.
     */
    public TaskSecrets(PoreloContext context) {
        this.context = context;
    }

    /**
     * Whether a vault entry's name is a task's own rather than a credential.
     *
     * @param name The entry's name.
     * @return true for {@link #PREFIX}, {@link #GRANT_PREFIX}, {@link #CLIENT_SECRET_PREFIX},
     *     {@link #TRANSPORT_PREFIX} and client registration names
     */
    public static boolean reserved(String name) {
        return VaultNames.reserved(name);
    }

    /**
     * Leaves a task's own entries out of what the vault holds, for anything that lists or chooses
     * credentials.
     *
     * @param entries Everything the vault holds.
     * @return Only the credentials.
     */
    public static Map<String, VaultEntry> credentialsOnly(Map<String, VaultEntry> entries) {
        return VaultNames.credentialsOnly(entries);
    }

    /**
     * Keeps a task's tokens, and prunes the entries of tasks that no longer exist.
     *
     * @param container The task's container.
     * @param tokens What to keep.
     * @param existing The containers that exist, including this one.
     * @return "" when they are kept, otherwise why they could not be - the task runs, and cannot
     *     come back after a reboot.
     */
    public String keep(String container, Tokens tokens, Set<String> existing) {
        return keep(container, tokens, () -> existing);
    }

    /**
     * Keeps a task's tokens, and prunes the entries of tasks that no longer exist, asking which
     * exist while the vault is held.
     *
     * @param container The task's container.
     * @param tokens What to keep.
     * @param existing Asks for the containers that exist, including this one; asked once, under the
     *     vault's lock.
     * @return "" when they are kept, otherwise why they could not be.
     */
    public String keep(
            String container, Tokens tokens, java.util.function.Supplier<Set<String>> existing) {
        try {
            return new TaskReservations(context)
                    .locked(() -> keepHeld(container, tokens, existing));
        } catch (java.io.IOException ex) {
            return "task ownership could not be checked, so its tokens could not be kept";
        }
    }

    private String keepHeld(
            String container, Tokens tokens, java.util.function.Supplier<Set<String>> existing) {
        if (tokens.gate() == null
                && tokens.provider() == null
                && tokens.routes().isEmpty()
                && tokens.repositories() == null) {
            return "";
        }
        final Optional<VaultFile.Opener> opener = context.opener();
        if (!context.vault().exists() || opener.isEmpty()) {
            return "the vault is "
                    + (context.vault().exists() ? "locked" : "not there")
                    + ", so this task's tokens could not be kept and it cannot come back after a reboot";
        }
        try {
            context.vault()
                    .update(
                            opener.get(),
                            entries -> {
                                final Map<String, VaultEntry> updated =
                                        new LinkedHashMap<>(entries);
                                // Asked here, under the vault's lock, not before it: a start beside
                                // this one that kept its tokens in between has its container by
                                // then, and its tokens are not pruned as a gone task's.
                                final Set<String> exist = new java.util.HashSet<>(existing.get());
                                try {
                                    exist.addAll(new TaskReservations(context).protectedNames());
                                } catch (java.io.IOException ex) {
                                    throw new java.io.UncheckedIOException(ex);
                                }
                                // Only a task's own entries, whose owner is a container: a grant or
                                // a transport's secrets are the account's, owned by no task.
                                // Pruning every reserved name took them too, at every task start
                                // (found on 2026-09-30: the transport's provisioning token gone).
                                updated.keySet()
                                        .removeIf(
                                                name ->
                                                        name.startsWith(PREFIX)
                                                                && !exist.contains(owner(name))
                                                                && new TaskReservations(context)
                                                                        .retired(owner(name)));
                                put(updated, container + GATE, tokens.gate());
                                put(updated, container + PROVIDER, tokens.provider());
                                put(updated, container + REPOSITORIES, tokens.repositories());
                                tokens.routes()
                                        .forEach(
                                                (name, token) ->
                                                        put(
                                                                updated,
                                                                container + ROUTE + name,
                                                                token));
                                return updated;
                            });
            return "";
        } catch (VaultException ex) {
            return "the vault could not be written ("
                    + ex.getMessage()
                    + "), so this task cannot come back after a reboot";
        }
    }

    /**
     * Reads a task's tokens back.
     *
     * @param container The task's container.
     * @return The tokens - both {@code null} when there is no vault - or empty when the vault is
     *     locked or unreadable.
     */
    public Optional<Tokens> read(String container) {
        if (!context.vault().exists()) {
            // No vault, so nothing was ever kept in it: that is "not kept", not "locked".
            return Optional.of(new Tokens(null, null));
        }
        return identified(container, () -> readHeld(container));
    }

    private Optional<Tokens> readHeld(String container) {
        final Optional<VaultFile.Opener> opener = context.opener();
        if (opener.isEmpty()) {
            return Optional.empty();
        }
        try {
            final Map<String, VaultEntry> entries = context.vault().read(opener.get());
            final Map<String, String> routes = new LinkedHashMap<>();
            final String routePrefix = PREFIX + container + ROUTE;
            entries.forEach(
                    (name, entry) -> {
                        if (name.startsWith(routePrefix)) {
                            routes.put(name.substring(routePrefix.length()), entry.value());
                        }
                    });
            return Optional.of(
                    new Tokens(
                            value(entries.get(PREFIX + container + GATE)),
                            value(entries.get(PREFIX + container + PROVIDER)),
                            routes,
                            value(entries.get(PREFIX + container + REPOSITORIES))));
        } catch (VaultException ex) {
            return Optional.empty();
        }
    }

    /**
     * Keeps a task's key and its certificate, beside its tokens.
     *
     * @param container The task's container.
     * @param signing The key and the certificate.
     * @return "" when they are kept, otherwise why not.
     */
    public String keepSigning(String container, Signing signing) {
        final Optional<VaultFile.Opener> opener = context.opener();
        if (!context.vault().exists() || opener.isEmpty()) {
            return "the vault is "
                    + (context.vault().exists() ? "locked" : "not there")
                    + ", so this task's key could not be kept";
        }
        try {
            context.vault()
                    .update(
                            opener.get(),
                            entries -> {
                                final Map<String, VaultEntry> updated =
                                        new LinkedHashMap<>(entries);
                                put(updated, container + SIGNING_KEY, signing.seed());
                                put(updated, container + CERTIFICATE, signing.certificate());
                                return updated;
                            });
            return "";
        } catch (VaultException ex) {
            return "the vault could not be written (" + ex.getMessage() + ")";
        }
    }

    /**
     * Keeps the forge token a host made for a task, for its gate to pass its branch on with.
     *
     * @param container The task's container.
     * @param token The token.
     * @return "" when it is kept, otherwise why not.
     */
    public String keepForgeToken(String container, String token) {
        final Optional<VaultFile.Opener> opener = context.opener();
        if (!context.vault().exists() || opener.isEmpty()) {
            return "the vault is "
                    + (context.vault().exists() ? "locked" : "not there")
                    + ", so this task's forge token could not be kept";
        }
        try {
            context.vault()
                    .update(
                            opener.get(),
                            entries -> {
                                final Map<String, VaultEntry> updated =
                                        new LinkedHashMap<>(entries);
                                put(updated, container + FORGE, token);
                                return updated;
                            });
            return "";
        } catch (VaultException ex) {
            return "the vault could not be written (" + ex.getMessage() + ")";
        }
    }

    /** The key the gateway adds toward the task's porelo-mcp, after the task's container name. */
    static final String MCP_KEY = "/mcp-key";

    /**
     * Returns the vault entry a task's porelo-mcp key is kept under, which the broker is told.
     *
     * @param container The task's container.
     * @return The entry's name.
     */
    public static String mcpKeyEntry(String container) {
        return PREFIX + container + MCP_KEY;
    }

    /**
     * Keeps the key the gateway adds toward a task's porelo-mcp, where its broker reads it and a
     * resume finds it again.
     *
     * @param container The task's container.
     * @param key The key.
     * @return "" when it is kept, otherwise why not.
     */
    public String keepMcpKey(String container, String key) {
        final Optional<VaultFile.Opener> opener = context.opener();
        if (!context.vault().exists() || opener.isEmpty()) {
            return "the vault is "
                    + (context.vault().exists() ? "locked" : "not there")
                    + ", so the key of this task's MCP endpoint could not be kept";
        }
        try {
            context.vault()
                    .update(
                            opener.get(),
                            entries -> {
                                final Map<String, VaultEntry> updated =
                                        new LinkedHashMap<>(entries);
                                put(updated, container + MCP_KEY, key);
                                return updated;
                            });
            return "";
        } catch (VaultException ex) {
            return "the vault could not be written (" + ex.getMessage() + ")";
        }
    }

    /**
     * Reads the key kept for a task's porelo-mcp.
     *
     * @param container The task's container.
     * @return It, or empty when there is none or the vault cannot be read.
     */
    public Optional<String> mcpKey(String container) {
        final Optional<VaultFile.Opener> opener = context.opener();
        if (!context.vault().exists() || opener.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(
                    value(context.vault().read(opener.get()).get(mcpKeyEntry(container))));
        } catch (VaultException ex) {
            return Optional.empty();
        }
    }

    /**
     * Reads the forge token a host made for a task.
     *
     * @param container The task's container.
     * @return It, or empty when there is none or the vault cannot be read.
     */
    public Optional<String> forgeToken(String container) {
        return identified(container, () -> forgeTokenHeld(container));
    }

    /**
     * Names every task whose forge token of a host's forge is kept, in one read of the vault, for
     * the daemon to hold the forge while such a task runs.
     *
     * @return Their containers, or empty when the vault is shut or cannot be read now, which says
     *     nothing about the tokens.
     */
    public Optional<java.util.Set<String>> withForgeToken() {
        final Optional<VaultFile.Opener> opener = context.opener();
        if (!context.vault().exists()) {
            return Optional.of(java.util.Set.of());
        }
        if (opener.isEmpty()) {
            return Optional.empty();
        }
        try {
            final java.util.Set<String> found = new java.util.TreeSet<>();
            context.vault()
                    .read(opener.get())
                    .forEach(
                            (name, entry) -> {
                                if (name.startsWith(PREFIX)
                                        && name.endsWith(FORGE)
                                        && name.length() > PREFIX.length() + FORGE.length()
                                        && value(entry) != null) {
                                    found.add(
                                            name.substring(
                                                    PREFIX.length(),
                                                    name.length() - FORGE.length()));
                                }
                            });
            return Optional.of(java.util.Set.copyOf(found));
        } catch (VaultException ex) {
            return Optional.empty();
        }
    }

    private Optional<String> forgeTokenHeld(String container) {
        final Optional<VaultFile.Opener> opener = context.opener();
        if (!context.vault().exists() || opener.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(
                    value(context.vault().read(opener.get()).get(PREFIX + container + FORGE)));
        } catch (VaultException ex) {
            return Optional.empty();
        }
    }

    /**
     * Reads a task's key and certificate back.
     *
     * @param container The task's container.
     * @return Both, or empty when there are none or the vault cannot be read.
     */
    public Optional<Signing> signing(String container) {
        return identified(container, () -> signingHeld(container));
    }

    private Optional<Signing> signingHeld(String container) {
        final Optional<VaultFile.Opener> opener = context.opener();
        if (!context.vault().exists() || opener.isEmpty()) {
            return Optional.empty();
        }
        try {
            final Map<String, VaultEntry> entries = context.vault().read(opener.get());
            final String seed = value(entries.get(PREFIX + container + SIGNING_KEY));
            final String certificate = value(entries.get(PREFIX + container + CERTIFICATE));
            return seed == null || certificate == null
                    ? Optional.empty()
                    : Optional.of(new Signing(seed, certificate));
        } catch (VaultException ex) {
            return Optional.empty();
        }
    }

    /** Reads only the forge token of the verified project-scoped task, in its actual namespace. */
    public Optional<String> forgeToken(String project, String task) {
        final TaskIdentity identity = TaskHistory.find(context, project, task);
        return identity == null ? Optional.empty() : forgeToken(identity);
    }

    /** Reads only the signing key of the verified project-scoped task, in its actual namespace. */
    public Optional<Signing> signing(String project, String task) {
        final TaskIdentity identity = TaskHistory.find(context, project, task);
        return identity == null ? Optional.empty() : signing(identity);
    }

    /** Reads only while this originally selected incarnation still owns the scope. */
    public Optional<Signing> signing(TaskIdentity identity) {
        return forIdentity(identity, () -> signingHeld(identity.container()));
    }

    /** Reads only while this originally selected incarnation still owns the scope. */
    public Optional<String> forgeToken(TaskIdentity identity) {
        return forIdentity(identity, () -> forgeTokenHeld(identity.container()));
    }

    /** Renews only the originally selected key, even if certification took time. */
    public String keepSigning(TaskIdentity identity, Signing signing) {
        try {
            return new TaskReservations(context)
                    .locked(
                            () ->
                                    new TaskIdentities(context).matches(identity)
                                            ? keepSigning(identity.container(), signing)
                                            : "the task's identity changed, so its certificate was not stored");
        } catch (java.io.IOException ex) {
            return "the task's identity could not be checked, so its certificate was not stored";
        }
    }

    private <T> Optional<T> identified(
            String container, java.util.function.Supplier<Optional<T>> read) {
        final var result = new TaskIdentities(context).lookup(container, null);
        return result instanceof TaskIdentities.Found found
                ? forIdentity(found.identity(), read)
                : Optional.empty();
    }

    private <T> Optional<T> forIdentity(
            TaskIdentity identity, java.util.function.Supplier<Optional<T>> read) {
        try {
            return new TaskReservations(context)
                    .locked(
                            () ->
                                    new TaskIdentities(context).matches(identity)
                                            ? read.get()
                                            : Optional.empty());
        } catch (java.io.IOException ex) {
            return Optional.empty();
        }
    }

    private boolean verified(String container) {
        final var identities = new TaskIdentities(context);
        return identities.lookup(container, null) instanceof TaskIdentities.Found found
                && identities.matches(found.identity());
    }

    /**
     * Forgets a task's tokens, as removing the task does.
     *
     * @param container The task's container.
     * @return "" when they are gone or there were none; otherwise why not - the next task's keep
     *     prunes them.
     */
    public String forget(String container) {
        try {
            final TaskReservations reservations = new TaskReservations(context);
            return reservations.locked(
                    () -> {
                        final var identity = new TaskIdentities(context).lookup(container, null);
                        final boolean absent =
                                identity instanceof TaskIdentities.Refused refused
                                        && refused.reason() == TaskIdentities.Reason.MISSING;
                        if (!verified(container)
                                && reservations.unmade(container) == null
                                && !(absent && reservations.retired(container))) {
                            return "the task's identity cannot be verified, so its secrets were retained";
                        }
                        return forgetHeld(container);
                    });
        } catch (java.io.IOException ex) {
            return "the task's ownership could not be checked, so its secrets were retained";
        }
    }

    private String forgetHeld(String container) {
        final Optional<VaultFile.Opener> opener = context.opener();
        if (!context.vault().exists()) {
            return "";
        }
        if (opener.isEmpty()) {
            return "the vault is locked, so its tokens stay there until a task is next started";
        }
        try {
            context.vault()
                    .update(
                            opener.get(),
                            entries -> {
                                final Map<String, VaultEntry> updated =
                                        new LinkedHashMap<>(entries);
                                // Everything the task's own: its tokens, its key and its
                                // certificate. The slash keeps porelo-p-task2's apart.
                                updated.keySet()
                                        .removeIf(
                                                name -> name.startsWith(PREFIX + container + "/"));
                                return updated;
                            });
            return "";
        } catch (VaultException ex) {
            return "its tokens could not be removed from the vault: " + ex.getMessage();
        }
    }

    /**
     * Reads a running task's tokens from its runtime directory, where the launch left them: the
     * gate's in its resume record, each broker's in its token files.
     *
     * @param runtime The task's runtime directory.
     * @return What is there.
     */
    public static Tokens fromRuntime(java.nio.file.Path runtime) {
        String gate = null;
        for (final TaskHelpers.Helper helper : TaskHelpers.readFrom(runtime).helpers()) {
            final String token = helper.environment().get(TaskState.GATE_TOKEN);
            if (token != null && !token.isBlank()) {
                gate = token;
            }
        }
        final String provider = tokenIn(runtime.resolve(PROVIDER_FILE));
        final Map<String, String> routes = new LinkedHashMap<>();
        final java.nio.file.Path directory = runtime.resolve(ROUTES_DIRECTORY);
        if (java.nio.file.Files.isDirectory(directory)) {
            try (java.util.stream.Stream<java.nio.file.Path> files =
                    java.nio.file.Files.list(directory)) {
                for (final java.nio.file.Path file :
                        files.filter(each -> each.getFileName().toString().endsWith(".token"))
                                .toList()) {
                    final String name = file.getFileName().toString();
                    final String token =
                            java.nio.file.Files.readString(
                                            file, java.nio.charset.StandardCharsets.UTF_8)
                                    .strip();
                    if (!token.isEmpty()) {
                        routes.put(name.substring(0, name.length() - ".token".length()), token);
                    }
                }
            } catch (java.io.IOException ex) {
                // A route whose token cannot be read has none to keep.
            }
        }
        return new Tokens(gate, provider, routes, tokenIn(runtime.resolve(REPOSITORY_FILE)));
    }

    /**
     * The token a broker wrote to a file, or {@code null}: one that wrote none has none to keep.
     */
    private static @Nullable String tokenIn(final java.nio.file.Path file) {
        if (!java.nio.file.Files.isRegularFile(file)) {
            return null;
        }
        try {
            final String token =
                    java.nio.file.Files.readString(file, java.nio.charset.StandardCharsets.UTF_8)
                            .strip();
            return token.isEmpty() ? null : token;
        } catch (java.io.IOException ex) {
            return null;
        }
    }

    /**
     * The repository broker's token file in a task's runtime directory, as {@code vault
     * repositories --token-file} writes it.
     */
    public static final String REPOSITORY_FILE = "repository.token";

    /**
     * The proxy's token file in a task's runtime directory, as {@code vault serve --token-file}
     * writes it.
     */
    public static final String PROVIDER_FILE = "vault.token";

    private static void put(Map<String, VaultEntry> entries, String name, @Nullable String value) {
        if (value != null && !value.isBlank()) {
            entries.put(PREFIX + name, VaultEntry.of(value));
        }
    }

    private static @Nullable String value(@Nullable VaultEntry entry) {
        return entry == null ? null : entry.value();
    }

    /**
     * Returns the task a reserved entry belongs to.
     *
     * <p>{@code task/<container>/<what>}: the container is what is between the prefix and the
     * <em>first</em> slash, since a container name has none. It took the last, which made a route
     * token's owner {@code <container>/route}: no task is called that, so every task start dropped
     * every other task's route tokens.
     *
     * @param name The entry's name, beginning with {@link #PREFIX}.
     * @return The container.
     */
    public static String owner(String name) {
        final String rest = name.substring(PREFIX.length());
        final int slash = rest.indexOf('/');
        return slash < 0 ? rest : rest.substring(0, slash);
    }
}
