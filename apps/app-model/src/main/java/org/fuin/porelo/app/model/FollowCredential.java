package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.GitCredentialNames;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.account.PinnedHostSsh;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.base.AgentPublicKeys;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.VaultShare;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.net.GitCertificates;
import org.fuin.porelo.vault.SshAgentServer;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * What a git command run on this host needs to reach a private repository, lent for its length.
 *
 * <p><strong>Why this exists.</strong> Every git command this host runs against a real remote - the
 * fetch that takes a project, the fetch that measures how far a mirror is behind, and the push that
 * forwards an approved change - ran in a plain environment: no agent, no token, nothing from the
 * vault. A private repository was therefore reachable exactly as far as the account's own ssh setup
 * reached, while the refusal said <em>"this account's vault is shut, so the credential a private
 * repository needs is out of reach"</em> - pointing at a vault that held nothing any of those paths
 * would have used. Found through the interface's dialog.
 *
 * <p><strong>Where the work comes from does not change the credential.</strong> An agent in a
 * container, a person at {@code gate approve}, the daemon reconciling on a timer: the connection is
 * made here, by this host, so it is answered here, once.
 *
 * <p><strong>An ssh key never leaves the vault.</strong> An agent is served in this process over a
 * socket in the runtime directory and closed when the command is done, exactly as a task gets one:
 * git asks for a signature and never holds anything it could keep. <strong>A token has to</strong>
 * - a bearer token is the secret that travels - so it goes to git through git's own credential
 * helper protocol over a pipe, never as an argument, and read-only is enough to follow.
 */
public final class FollowCredential implements AutoCloseable {

    /**
     * The one name a lent token reaches git under, whatever variable, file or entry it came from:
     * no name a person declared steers git, its shell or its transport. The helper git starts reads
     * it from here.
     */
    static final String TOKEN = "PORELO_GIT_CREDENTIAL_TOKEN";

    /** The most a token file may hold, in bytes; anything longer is no token. */
    private static final int FILE_LIMIT = 64 * 1024;

    /** Where a wrong passphrase is said, when a command asks for a shut vault. */
    private static final java.io.PrintWriter STDERR =
            new java.io.PrintWriter(
                    new java.io.OutputStreamWriter(
                            System.err, java.nio.charset.StandardCharsets.UTF_8),
                    true);

    /**
     * Returns what to type to store what this URL needs.
     *
     * @param url The repository.
     * @return The command, naming the host and the kind.
     */
    public static String storeCommand(final String url) {
        return GitCredentialNames.storeCommandFor(url);
    }

    private final Map<String, String> environment;

    private final @Nullable SshAgentServer agent;

    private final @Nullable Path socket;

    private final boolean vaultShut;

    /** Whether anything was lent, rather than only the destination's policy given. */
    private final boolean lending;

    /** Each secret lent, in each form git may say it back. */
    private final java.util.Set<String> secrets;

    /** The id of the credential lent, or {@code null} when nothing was lent. */
    private final @Nullable String entry;

    /** Whether a change of the access shows on this machine; see {@link #traced()}. */
    private final boolean traced;

    private FollowCredential(
            final Map<String, String> environment,
            final @Nullable SshAgentServer agent,
            final @Nullable Path socket,
            final boolean vaultShut) {
        this(environment, agent, socket, vaultShut, !environment.isEmpty());
    }

    private FollowCredential(
            final Map<String, String> environment,
            final @Nullable SshAgentServer agent,
            final @Nullable Path socket,
            final boolean vaultShut,
            final boolean lending) {
        this(environment, agent, socket, vaultShut, lending, java.util.Set.of());
    }

    private FollowCredential(
            final Map<String, String> environment,
            final @Nullable SshAgentServer agent,
            final @Nullable Path socket,
            final boolean vaultShut,
            final boolean lending,
            final java.util.Set<String> secrets) {
        this(environment, agent, socket, vaultShut, lending, secrets, null);
    }

    private FollowCredential(
            final Map<String, String> environment,
            final @Nullable SshAgentServer agent,
            final @Nullable Path socket,
            final boolean vaultShut,
            final boolean lending,
            final java.util.Set<String> secrets,
            final @Nullable String entry) {
        this(environment, agent, socket, vaultShut, lending, secrets, entry, false);
    }

    private FollowCredential(
            final Map<String, String> environment,
            final @Nullable SshAgentServer agent,
            final @Nullable Path socket,
            final boolean vaultShut,
            final boolean lending,
            final java.util.Set<String> secrets,
            final @Nullable String entry,
            final boolean traced) {
        this.environment = environment;
        this.agent = agent;
        this.socket = socket;
        this.vaultShut = vaultShut;
        this.lending = lending;
        this.secrets = java.util.Set.copyOf(secrets);
        this.entry = entry;
        this.traced = traced;
    }

    /**
     * Returns this lease, naming the credential it lends when it lends anything.
     *
     * @param credential The credential lent.
     * @return The lease.
     */
    private FollowCredential naming(final Credential credential) {
        return lending
                ? new FollowCredential(
                        environment,
                        agent,
                        socket,
                        vaultShut,
                        true,
                        secrets,
                        credential.id(),
                        fromTheVaultAlone(credential))
                : this;
    }

    /** Whether nothing but the vault says what is lent, the user's name among it. */
    private static boolean fromTheVaultAlone(final Credential credential) {
        final String login = credential.login();
        return credential.source() == Credential.Source.VAULT
                && (login == null || !login.startsWith("$"));
    }

    /** Lends nothing to an address nothing is declared for: over ssh the person's keys act then. */
    private static FollowCredential undeclared(final String url) {
        return new FollowCredential(
                Map.of(),
                null,
                null,
                false,
                false,
                java.util.Set.of(),
                null,
                GitCredentialNames.kindOf(url) == GitCredentialNames.Kind.TOKEN);
    }

    /**
     * Returns this lease, knowing the secret it hands git, when it hands git anything.
     *
     * @param user The user name git sends with it.
     * @param secret The value.
     * @return The lease.
     */
    private FollowCredential holding(final String user, final String secret) {
        return new FollowCredential(
                environment,
                agent,
                socket,
                vaultShut,
                lending,
                org.fuin.porelo.organization.access.FetchAccess.Lease.formsOf(user, secret));
    }

    /**
     * Lends nothing and records whether the vault is shut.
     *
     * @param vaultShut Whether the vault exists and is shut.
     * @return The lease.
     */
    private static FollowCredential nothingLent(final boolean vaultShut) {
        return new FollowCredential(Map.of(), null, null, vaultShut, false);
    }

    /**
     * Lends what a command needs to reach a URL, for the length of that command.
     *
     * @param context The machine.
     * @param url Where it is about to connect.
     * @param label Names the socket, so two commands cannot collide.
     * @return Something to close. It may hold nothing at all, which is the ordinary case for a
     *     public destination and is never an error here - the command decides that.
     */
    static FollowCredential open(
            final PoreloContext context, final String url, final String label) {
        return open(context, url, label, "git");
    }

    /**
     * Lends as {@link #open(PoreloContext, String, String)} does, chosen among the credentials the
     * caller finds.
     *
     * @param context The machine.
     * @param url Where it is about to connect.
     * @param label Names the socket.
     * @param needs Finds the credential, made anew for each look.
     * @return Something to close.
     */
    static FollowCredential open(
            final PoreloContext context,
            final String url,
            final String label,
            final java.util.function.Supplier<NeedCredentials> needs) {
        return lending(context, url, label, null, needs);
    }

    /**
     * Returns the id of the credential holding the ssh key that reaches a URL, as {@link #open}
     * would lend it: the credential declared for it by what git needs there.
     *
     * @param context The machine.
     * @param url An ssh address.
     * @return The credential's id, or {@code null} when the address takes no key or no key in the
     *     vault is declared for it.
     */
    public static @Nullable String sshKeyFor(final PoreloContext context, final String url) {
        if (GitCredentialNames.kindOf(url) != GitCredentialNames.Kind.KEY) {
            return null;
        }
        final Credential declared = new NeedCredentials(context).git(url, "push");
        return declared != null
                        && "ssh-key".equals(declared.kind())
                        && declared.source() == Credential.Source.VAULT
                ? declared.id()
                : null;
    }

    /**
     * Lends what a command needs to reach a URL, for a stated purpose.
     *
     * @param context The machine.
     * @param url Where it is about to connect.
     * @param label Names the socket.
     * @param purpose What the caller is doing, such as {@code git}. A token that may push packages
     *     has no business authenticating a clone unless somebody said so.
     * @return Something to close.
     */
    static FollowCredential open(
            final PoreloContext context,
            final String url,
            final String label,
            final String purpose) {
        return open(context, url, label, purpose, null);
    }

    /**
     * Lends the organization's own declared token to a repository of the same forge and the same
     * repository name, such as a proposal's branch or a person's fork of it, when nothing is
     * declared for that repository itself. Every other case is left to the usual lending.
     *
     * @param context The machine.
     * @param target Where it is about to connect.
     * @param read The organization's address and adapter, as the caller read them.
     * @return The lease, or {@code null} when the organization's token does not reach the target.
     */
    public static @Nullable FollowCredential openForOrganization(
            final PoreloContext context, final String target, final OrganizationForge read) {
        final org.fuin.porelo.organization.ForgeAddress organization = read.address();
        if (!organization.url().startsWith("https://") || !target.startsWith("https://")) {
            return null;
        }
        final org.fuin.porelo.organization.ForgeAddress destination;
        try {
            destination = org.fuin.porelo.organization.ForgeAddress.of(target);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        final NeedCredentials needs = new NeedCredentials(context).forOrganization(read);
        final Credential declared = needs.git(organization.url(), "fetch");
        if (!destination.forge().equals(organization.forge())
                || !destination.repository().equals(organization.repository())
                || needs.git(target, "fetch") != null
                || declared == null
                || !"token".equals(declared.kind())) {
            return null;
        }
        return open(context, target, "organization", "git", declared);
    }

    /**
     * Lends a credential that has not been recorded yet.
     *
     * @param context The machine.
     * @param url Where it is about to connect.
     * @param label Names the socket.
     * @param purpose What the caller is doing.
     * @param offered A credential to use INSTEAD of whatever is recorded, or {@code null}. What
     *     makes it possible to ask a host about a key somebody is only considering - asking with
     *     the recorded credential instead would answer about a different key, or about none, and
     *     say nothing about the one in front of them.
     * @return The lease.
     */
    static FollowCredential open(
            final PoreloContext context,
            final String url,
            final String label,
            final String purpose,
            final @Nullable Credential offered) {
        return lending(context, url, label, offered, () -> new NeedCredentials(context));
    }

    private static FollowCredential lending(
            final PoreloContext context,
            final String url,
            final String label,
            final @Nullable Credential offered,
            final java.util.function.Supplier<NeedCredentials> needs) {
        final Map<String, String> policy = policyFor(context, url);
        final FollowCredential credential = credentialFor(context, url, label, offered, needs);
        final Map<String, String> environment = new java.util.LinkedHashMap<>(policy);
        environment.putAll(credential.environment);
        return new FollowCredential(
                Map.copyOf(environment),
                credential.agent,
                credential.socket,
                credential.vaultShut,
                credential.lending,
                credential.secrets,
                credential.entry,
                credential.traced);
    }

    private static FollowCredential credentialFor(
            final PoreloContext context,
            final String url,
            final String label,
            final @Nullable Credential offered,
            final java.util.function.Supplier<NeedCredentials> needs) {
        if (!GitCredentialNames.namesOneHost(url)) {
            return new FollowCredential(Map.of(), null, null, false);
        }
        if (offered != null) {
            return lend(context, offered, url, label).naming(offered);
        }
        // Nothing lent still needs the destination's policy: an ssh origin reached with the
        // developer's own agent key is checked against this machine's known hosts, strictly, or ssh
        // refuses a host this machine vouched for.
        return switch (chosen(context, url, needs)) {
            case Token.Found found ->
                    lend(context, found.credential(), url, label).naming(found.credential());
            // A shut vault without a record for this address says nothing about the address: a
            // public destination goes on without a token, as before the move was retried here.
            case Token.Shut shut -> undeclared(url);
            case Token.None none -> undeclared(url);
        };
    }

    /**
     * What answers git's credential request for an https address, found by the rule a lend follows
     * and without lending anything: no socket, no helper, and nobody asked for a passphrase.
     */
    public sealed interface Token {

        /**
         * The credential the address takes.
         *
         * @param credential Where its value lives.
         * @param user The user the credential states for git, or {@code null} when it states none.
         */
        record Found(Credential credential, @Nullable String user) implements Token {}

        /** The vault exists and is shut, so what it holds for the address cannot be told. */
        record Shut() implements Token {}

        /** Nothing a helper answers with: no credential for it, not https, or a key. */
        record None() implements Token {}
    }

    /**
     * Returns the credential a lend would hand git for an https address, by the same rule: the
     * credential the account declared for it, opening an available vault on a miss so its old forge
     * entries move before choosing again. Never prompts: the caller is git, at no terminal.
     *
     * @param context The machine.
     * @param url The https address.
     * @return The credential, {@link Token.Shut} when the vault that would answer is shut, or
     *     {@link Token.None} for an address that is not https, names more than one host, or takes a
     *     key.
     */
    public static Token tokenFor(final PoreloContext context, final String url) {
        if (GitCredentialNames.kindOf(url) != GitCredentialNames.Kind.TOKEN
                || !GitCredentialNames.namesOneHost(url)
                || GitCredentialNames.helperScopeOf(url) == null
                || url.replaceFirst("^[a-zA-Z][a-zA-Z0-9+.-]*://", "")
                        .split("/", 2)[0]
                        .contains("@")) {
            // An address with a user part may be taken for two hosts, so it names no token.
            return new Token.None();
        }
        final Token chosen = chosen(context, url, () -> new NeedCredentials(context));
        if (!(chosen instanceof Token.Found found)) {
            return chosen;
        }
        final Credential credential = found.credential();
        if ("ssh-key".equals(credential.kind()) || credential.source() == Credential.Source.AGENT) {
            return new Token.None();
        }
        if (credential.source() == Credential.Source.VAULT && vaultShut(context)) {
            return new Token.Shut();
        }
        return new Token.Found(credential, userOf(context, credential));
    }

    /**
     * Returns the user name git sends with a credential's token: the one the credential states,
     * else the one the adapter of its instance declares.
     *
     * @param context The machine.
     * @param credential The credential.
     * @param url The web address git connects to.
     * @return The user name.
     * @throws CredentialRefusal When the credential states none and no adapter there declares one.
     */
    public static String userFor(
            final PoreloContext context, final Credential credential, final String url) {
        final String stated = userOf(context, credential);
        if (stated != null) {
            return stated;
        }
        final String adapter = credential.instance().adapter();
        return "git".equals(adapter) ? userAt(context, url) : declaredBy(context, adapter);
    }

    /**
     * Returns the user name the adapter of the forge at an address declares for a token.
     *
     * @param context The machine.
     * @param url The web address git connects to.
     * @return The user name.
     * @throws CredentialRefusal When no adapter, or more than one, is at the address, or the one
     *     there declares none.
     */
    public static String userAt(final PoreloContext context, final String url) {
        final String adapter;
        try {
            adapter =
                    new NeedCredentials(context)
                            // Git may ask for a host with no slash after it.
                            .forgeInstance(
                                    java.net.URI.create(
                                            NeedCredentials.origin(java.net.URI.create(url))))
                            .adapter();
        } catch (CredentialRefusal ex) {
            throw new CredentialRefusal(
                    ex.outcome(),
                    "no user name for a token there: "
                            + ex.getMessage()
                            + "; or declare the token's credential with --account");
        }
        return declaredBy(context, adapter);
    }

    private static String declaredBy(final PoreloContext context, final String adapter) {
        return org.fuin.porelo.app.account.ForgeFactsView.of(context)
                .gitUserName(adapter)
                .orElseThrow(
                        () ->
                                new CredentialRefusal(
                                        "INSTANCE_UNKNOWN",
                                        "the forge adapter "
                                                + adapter
                                                + " does not name the user for a token; install one"
                                                + " that does, or declare the token's credential"
                                                + " with --account"));
    }

    /** Whether the vault exists and nothing at hand opens it. */
    private static boolean vaultShut(final PoreloContext context) {
        return context.vault().exists() && context.opener().isEmpty();
    }

    /**
     * Chooses the declared record, retrying a miss after an available vault's opening hook has
     * moved its old forge entries. A shut vault stays shut and nobody is asked.
     */
    private static Token chosen(
            final PoreloContext context,
            final String url,
            final java.util.function.Supplier<NeedCredentials> needs) {
        final Credential declared = needs.get().git(url, null);
        if (declared != null) {
            return new Token.Found(declared, null);
        }
        if (!context.vault().exists()) {
            return new Token.None();
        }
        if (context.opener().isEmpty()) {
            return new Token.Shut();
        }
        final Credential moved = needs.get().git(url, null);
        return moved == null ? new Token.None() : new Token.Found(moved, null);
    }

    /**
     * Lends one declared credential.
     *
     * @param context The machine.
     * @param credential What to lend.
     * @param url Where git is about to connect, which is what a token is lent to.
     * @param label Names the socket.
     * @return The lease.
     */
    private static FollowCredential lend(
            final PoreloContext context,
            final Credential credential,
            final String url,
            final String label) {
        return switch (credential.source()) {
            case AGENT -> fromAgent(context, credential);
            case FILE -> fromFile(context, credential, url);
            case ENVIRONMENT -> fromEnvironment(context, credential, url);
            case VAULT -> fromVault(context, credential, url, label);
        };
    }

    private static FollowCredential fromAgent(PoreloContext context, Credential credential) {
        if ((credential.location() == null || credential.location().isBlank())) {
            return new FollowCredential(
                    Map.of("GIT_SSH_COMMAND", sshCommand(context, null)), null, null, false);
        }
        final String publicKey =
                AgentPublicKeys.select(
                        context, java.util.Objects.requireNonNull(credential.location()));
        try {
            final Path directory = context.paths().xdg().runtime().resolve("porelo");
            Directories.create(directory);
            final Path identity = Files.createTempFile(directory, "git-identity-", ".pub");
            Files.writeString(identity, publicKey + "\n", java.nio.charset.StandardCharsets.UTF_8);
            final Map<String, String> environment = new java.util.LinkedHashMap<>();
            environment.put("GIT_SSH_COMMAND", sshCommand(context, identity.toString()));
            final String socket = context.environment().apply("SSH_AUTH_SOCK");
            if (socket != null) environment.put("SSH_AUTH_SOCK", socket);
            return new FollowCredential(Map.copyOf(environment), null, identity, false);
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot place the selected public identity", ex);
        }
    }

    /** Arguments for directly asking SSH about the selected public identity. */
    List<String> identityArguments() {
        return agent == null && socket != null
                ? List.of("-F", "/dev/null", "-i", socket.toString(), "-o", "IdentitiesOnly=yes")
                : List.of();
    }

    private static FollowCredential fromFile(
            final PoreloContext context, final Credential credential, final String url) {
        if (!Files.isReadable(Path.of(java.util.Objects.requireNonNull(credential.location())))) {
            return new FollowCredential(Map.of(), null, null, false);
        }
        if ("ssh-key".equals(credential.kind())) {
            // Named to ssh rather than read here. A key in somebody's own ~/.ssh is theirs: this
            // does not copy it, does not parse it, and does not care what algorithm it is -
            // IdentitiesOnly so that the one they named is the one offered.
            return new FollowCredential(
                    Map.of(
                            "GIT_SSH_COMMAND",
                            sshCommand(
                                    context,
                                    java.util.Objects.requireNonNull(credential.location()))),
                    null,
                    null,
                    false);
        }
        final String secret =
                readOnce(Path.of(java.util.Objects.requireNonNull(credential.location())));
        return secret == null
                ? new FollowCredential(Map.of(), null, null, false)
                : lendToken(context, credential, url, secret);
    }

    /**
     * Reads a token file once: a regular file, not reached through a link, of a size a token has. A
     * FIFO is never opened, so one with no writer cannot hold the lease.
     */
    public static @Nullable String readOnce(final Path file) {
        try {
            final java.nio.file.attribute.BasicFileAttributes attributes =
                    Files.readAttributes(
                            file,
                            java.nio.file.attribute.BasicFileAttributes.class,
                            java.nio.file.LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.size() > FILE_LIMIT) {
                return null;
            }
            try (java.io.InputStream in = Files.newInputStream(file)) {
                final byte[] bytes = in.readNBytes(FILE_LIMIT + 1);
                return bytes.length > FILE_LIMIT
                        ? null
                        : new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
            }
        } catch (final IOException | RuntimeException ex) {
            return null;
        }
    }

    /**
     * Lends a token the lease has read once: git's helper is handed that value, under porelo's own
     * name, and reads no source of its own, so the value taken out of git's words is the value
     * lent.
     */
    private static FollowCredential lendToken(
            final PoreloContext context,
            final Credential credential,
            final String url,
            final String secret) {
        final String value = secret.strip();
        if (value.isEmpty()) {
            return new FollowCredential(Map.of(), null, null, false);
        }
        final String scope = GitCredentialNames.helperScopeOf(url);
        if (scope == null) {
            return new FollowCredential(Map.of(), null, null, false);
        }
        // One name for what git sends and for what is taken out of its words.
        final String user = userFor(context, credential, scope);
        final FollowCredential lent = helper(context, scope, user);
        final Map<String, String> named = new java.util.LinkedHashMap<>(lent.environment);
        named.put(TOKEN, value);
        return new FollowCredential(named, null, null, false).holding(user, secret);
    }

    private static FollowCredential fromEnvironment(
            final PoreloContext context, final Credential credential, final String url) {
        // Asked of the machine: the helper git starts reads the same variable, which a caller
        // running git in an environment of its own passes on.
        final String declared =
                context.environment()
                        .apply(java.util.Objects.requireNonNull(credential.location()));
        if (declared == null) {
            return new FollowCredential(Map.of(), null, null, false);
        }
        if ("ssh-key".equals(credential.kind())) {
            // A key in a variable is not a thing ssh can be pointed at, and writing it to a file to
            // make one would be this creating the copy somebody asked it not to make.
            return new FollowCredential(Map.of(), null, null, false);
        }
        return lendToken(context, credential, url, declared);
    }

    private static FollowCredential fromVault(
            final PoreloContext context,
            final Credential credential,
            final String url,
            final String label) {
        // At a terminal a shut vault is opened here for this command; the daemon has none and waits
        // as before.
        context.openIfShut(true, false, STDERR);
        if (context.vault().exists() && context.opener().isEmpty()) {
            return new FollowCredential(Map.of(), null, null, true);
        }
        org.fuin.porelo.vault.@Nullable VaultEntry held;
        try {
            held = new NeedCredentials(context).secretOf(credential);
        } catch (VaultException | CredentialRefusal ex) {
            // A sign-in that ended or could not be renewed lends nothing: the use finds no secret
            // and says so as it does for a vault without one.
            held = null;
        }
        if (held == null) {
            return new FollowCredential(Map.of(), null, null, false);
        }
        Credential use = credential;
        if (!credential.confirmed()) {
            // A credential moved from an old entry, or one whose instance could not be asked,
            // is asked at its first use; another account refuses it by name.
            try {
                use = new CredentialDeclarations(context).confirm(credential, held, url);
            } catch (IOException ex) {
                // The check is left for the next use.
            }
        }
        return fromEntry(context, use, url, label, held);
    }

    /** Lends a proposed secret in memory while its account is checked before storage. */
    static FollowCredential fromEntry(
            PoreloContext context,
            Credential credential,
            String url,
            String label,
            org.fuin.porelo.vault.VaultEntry held) {
        if (!"ssh-key".equals(credential.kind())) {
            // git starts the helper as a process of its own, which a passphrase typed here does
            // not reach: lent, the fetch failed for no reason anybody was told.
            return opensOnlyHere(context)
                    ? new FollowCredential(Map.of(), null, null, true)
                    : lendToken(context, credential, url, held.value());
        }
        final org.fuin.porelo.vault.AgentKey key;
        try {
            // Whatever shape the entry is - an Ed25519 seed from before, or a key file.
            key = org.fuin.porelo.vault.StoredKey.of(held.value(), credential.id());
        } catch (final VaultException | IllegalArgumentException ex) {
            // There and unusable, which is not the same as absent and must not be reported as it.
            return new FollowCredential(Map.of(), null, null, false);
        }
        try {
            final Path where = socketFor(context, label);
            Directories.create(where.getParent());
            Files.deleteIfExists(where);
            final SshAgentServer serving = new SshAgentServer(where, List.of(key));
            Thread.ofVirtual().start(serving);
            return new FollowCredential(
                    Map.of(
                            "SSH_AUTH_SOCK",
                            where.toString(),
                            "GIT_SSH_COMMAND",
                            sshCommand(context, null) + " -F /dev/null -o IdentityFile=none"),
                    serving,
                    where,
                    false);
        } catch (final IOException | RuntimeException ex) {
            return new FollowCredential(Map.of(), null, null, false);
        }
    }

    /**
     * Says whether the vault opens in this process alone: by a passphrase typed here, with nothing
     * in the keyring and no device share another process would find.
     */
    private static boolean opensOnlyHere(final PoreloContext context) {
        if (context.vault().isHostVault()) {
            return false;
        }
        final java.util.Optional<char[]> kept =
                new org.fuin.porelo.vault.PassphraseTiers(
                                org.fuin.porelo.vault.KernelKeyring.source(
                                        context.paths().vault().vaultKeyringKey()))
                        .passphrase();
        if (kept.isPresent()) {
            java.util.Arrays.fill(kept.get(), '\0');
            return false;
        }
        final java.util.Optional<byte[]> share = VaultShare.held(context.paths());
        share.ifPresent(held -> java.util.Arrays.fill(held, (byte) 0));
        return share.isEmpty();
    }

    /**
     * Points git at the helper that answers its credential protocol.
     *
     * <p>What travels as an argument is where the value lives, never the value: {@code
     * /proc/<pid>/cmdline} is world readable on both supported distributions.
     *
     * <p><strong>A leading {@code !}.</strong> git runs a helper value as a shell snippet only when
     * it starts with {@code !}, and as a program only when it is an absolute path; anything else
     * names a {@code git credential-<name>} command. The quoted path was the third kind, so git
     * never ran it and no token reached a forge over https (found on a test host, 2026-10-27).
     *
     * <p><strong>The key is the address fetched, not the record's match.</strong> git matches it
     * against the address's whole authority, and a record for a host also covers that host's ports,
     * so a key built from the record missed a forge on its own port and no token went out.
     *
     * <p><strong>The helper is told where the account is.</strong> It reads the vault this command
     * checked, whatever environment git runs in: a check that runs git without the account's home,
     * so that libcurl reads no {@code .netrc} of it, still lends the account's token.
     */
    private static FollowCredential helper(
            final PoreloContext context, final String scope, final String user) {
        return new FollowCredential(
                Map.of(
                        "PORELO_GIT_CREDENTIAL_CONFIG",
                        "credential."
                                + scope
                                + ".helper=!"
                                + account(context)
                                + word(PoreloBinary.path().toString())
                                + " vault credential --env "
                                + word(TOKEN)
                                + " --username "
                                + word(user)),
                null,
                null,
                false);
    }

    /**
     * Returns what to add to git's environment.
     *
     * @return The destination's policy and any lent credential's variables.
     */
    public Map<String, String> environment() {
        final Map<String, String> copy = new java.util.LinkedHashMap<>(environment);
        copy.remove("PORELO_GIT_CREDENTIAL_CONFIG");
        return Map.copyOf(copy);
    }

    /**
     * Returns what git needs, including the host-key policy when nothing was lent.
     *
     * @param context The machine.
     * @param url Where git is about to connect.
     * @return The variables.
     */
    Map<String, String> environmentFor(final PoreloContext context, final String url) {
        // Every lease comes from open(), which already put this destination's policy in.
        return environment();
    }

    /**
     * Returns what has to go on git's command line before the verb, if anything.
     *
     * <p>Only {@code -c credential.<url>.helper=...}, which is configuration rather than a secret:
     * it names the vault entry, and the value is read by the helper git runs.
     *
     * @return The arguments, empty when none are needed.
     */
    public List<String> arguments() {
        final String configured = environment.get("PORELO_GIT_CREDENTIAL_CONFIG");
        final List<String> arguments = new java.util.ArrayList<>();
        if ("0".equals(environment.get("GIT_TERMINAL_PROMPT"))) {
            arguments.addAll(List.of("-c", "credential.helper="));
        }
        if (configured != null) arguments.addAll(List.of("-c", configured));
        return List.copyOf(arguments);
    }

    /**
     * Returns each value lent that git could say back, in each form it may say it.
     *
     * @return The values, empty when no secret was lent.
     */
    public java.util.Set<String> secretsLent() {
        return secrets;
    }

    /**
     * Returns the id of the credential this lease lends, which names its entry and never holds its
     * value.
     *
     * @return The id, or {@code null} when nothing was lent.
     */
    public @Nullable String entry() {
        return entry;
    }

    /**
     * Tells whether a key was actually lent.
     *
     * @return {@code true} when git was given an agent.
     */
    boolean lent() {
        return lending;
    }

    /**
     * Tells whether a change of this access shows on this machine, in its vault or its
     * declarations: a credential of the vault, or none for an https address none is declared for.
     *
     * @return Whether it does.
     */
    boolean traced() {
        return traced;
    }

    /**
     * Tells whether the vault exists and is shut.
     *
     * @return {@code true} when unlocking is the thing that would help.
     */
    boolean vaultShut() {
        return vaultShut;
    }

    /**
     * Tells whether a URL is one this machine has a credential for at all.
     *
     * <p>A local path that cannot be reached is not explained by a missing credential, and saying
     * so would send somebody to store one that changes nothing.
     *
     * @param url What is being reached.
     * @return {@code true} for an ssh or https URL.
     */
    static boolean needsACredential(final String url) {
        return GitCredentialNames.kindOf(url) != GitCredentialNames.Kind.NONE;
    }

    /**
     * Returns what git should run instead of plain ssh.
     *
     * <p><strong>This belongs to the destination, not to the credential.</strong> It used to be
     * built only where a key was lent, so a machine with nothing to lend ran git with no policy at
     * all - and ssh went looking for {@code ssh-askpass} in a daemon, failed on the host key, and
     * the answer blamed the vault. An ssh destination needs the policy whether or not anything can
     * be lent to it.
     *
     * <p><strong>Strict, never accept-new.</strong> A host nobody has vouched for stops the work
     * and is answered as a question - see {@link HostKeys}.
     *
     * @param context The machine.
     * @param identityFile A key file to name, or {@code null}.
     * @return The command for {@code GIT_SSH_COMMAND}.
     */
    static String sshCommand(final PoreloContext context, final @Nullable String identityFile) {
        // Shell quoting and SSH's own path quoting are separate: both must keep the pin whole.
        final String policy =
                PinnedHostSsh.options(knownHosts(context)).stream()
                        .map(
                                option ->
                                        option.startsWith("UserKnownHostsFile=")
                                                ? word(option)
                                                : option)
                        .collect(java.util.stream.Collectors.joining(" "));
        return "ssh "
                + policy
                + (identityFile == null
                        ? ""
                        : " -i " + word(identityFile) + " -o IdentitiesOnly=yes");
    }

    /**
     * The account's directories and vault as variables before the helper's name: paths, never a
     * secret, so they may stand on git's command line.
     */
    private static String account(final PoreloContext context) {
        final org.fuin.porelo.core.config.XdgPaths xdg = context.paths().xdg();
        return "HOME="
                + word(xdg.home().toString())
                + " XDG_CONFIG_HOME="
                + word(String.valueOf(xdg.config().getParent()))
                + " XDG_DATA_HOME="
                + word(String.valueOf(xdg.data().getParent()))
                + " XDG_STATE_HOME="
                + word(String.valueOf(xdg.state().getParent()))
                + " XDG_RUNTIME_DIR="
                + word(String.valueOf(xdg.runtime().getParent()))
                + " "
                + PoreloPaths.VAULT_VARIABLE
                + "="
                + word(context.vault().path().toAbsolutePath().toString())
                + " ";
    }

    /** One shell word, whatever it holds. */
    private static String word(final String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    /**
     * Returns the environment for reaching a URL, whether or not anything is lent.
     *
     * @param context The machine.
     * @param url Where git is about to connect.
     * @return The destination's SSH or TLS policy.
     */
    static Map<String, String> policyFor(final PoreloContext context, final String url) {
        final Map<String, String> environment =
                new java.util.LinkedHashMap<>(
                        GitCredentialNames.kindOf(url) == GitCredentialNames.Kind.KEY
                                ? Map.of("GIT_SSH_COMMAND", sshCommand(context, null))
                                : new GitCertificates(context.paths().xdg()).environment(url));
        if (GitCredentialNames.kindOf(url) == GitCredentialNames.Kind.KEY) {
            // The agent that is there now, which need not be the one this process started with.
            final String agent = context.environment().apply("SSH_AUTH_SOCK");
            if (agent != null) environment.put("SSH_AUTH_SOCK", agent);
        }
        if (!context.input().canPrompt()) environment.putAll(UnattendedGit.environment());
        return Map.copyOf(environment);
    }

    /**
     * Returns the username to send, reading it from the environment when it names a variable.
     *
     * <p>One field and one rule: a {@code user} that begins with {@code $} is read from this
     * machine's environment, and anything else is the name itself. A username is not a secret, but
     * on a CI runner it arrives the same way the token does - and a second field for it would be
     * one more thing to keep in step.
     *
     * @param context The machine, whose environment a variable is read from.
     * @param credential The record.
     * @return The username, or {@code null} when there is none or the variable is not set.
     */
    private static @Nullable String userOf(
            final PoreloContext context, final Credential credential) {
        final String said = credential.login();
        if (said == null || said.isBlank()) {
            return null;
        }
        if (!said.startsWith("$")) {
            return said;
        }
        final String value = context.environment().apply(said.substring(1));
        return value == null || value.isBlank() ? null : value;
    }

    static Path socketFor(final PoreloContext context, final String label) {
        // In the runtime directory, because a unix socket path is short by nature and a state
        // directory nested under a home directory runs out of room at 108 characters. One of its
        // own per lend: under the label alone, a lend removed what another lent there a moment
        // before - a fetch by the daemon and one at the command line at once - and that one's
        // fetch failed.
        return context.paths()
                .xdg()
                .runtime()
                .resolve("porelo")
                .resolve(
                        "git-" + label + "-" + Long.toHexString(LENDS.nextLong() >>> 32) + ".sock");
    }

    /** Names each lend's socket apart from every other's. */
    private static final java.security.SecureRandom LENDS = new java.security.SecureRandom();

    /**
     * Returns where host keys are remembered, making the directory if it is not there.
     *
     * @param context The machine.
     * @return The file.
     */
    public static Path knownHostsFile(final PoreloContext context) {
        return knownHosts(context);
    }

    private static Path knownHosts(final PoreloContext context) {
        // state() is ALREADY '<XDG_STATE_HOME>/porelo', so resolving 'porelo' onto it wrote
        // '.../state/porelo/porelo/known_hosts' - a directory nothing creates, so ssh warned
        // "Failed to add the host to the list of known hosts" on every single fetch and learned
        // nothing from one fetch to the next. Found by an interface that read the warning instead
        // of skipping past it.
        final Path file = context.paths().xdg().state().resolve("known_hosts");
        try {
            Directories.create(file.getParent());
        } catch (final IOException ex) {
            // ssh will say it could not write; that is its message to give, not ours to guess at.
            return file;
        }
        return file;
    }

    @Override
    public void close() {
        if (agent != null) {
            agent.close();
        }
        if (socket != null) {
            try {
                Files.deleteIfExists(socket);
            } catch (final IOException ex) {
                // A socket file left behind is tidied by the next follow, which deletes it before
                // binding. Failing a follow over it would be the wrong trade.
                return;
            }
        }
    }
}
