package org.fuin.porelo.app.vault;

import static org.fuin.porelo.app.vault.LoginRun.loopbackOverSsh;
import static org.fuin.porelo.app.vault.LoginSweeps.copiesBase;
import static org.fuin.porelo.app.vault.LoginSweeps.sweepLeftoverCopies;
import static org.fuin.porelo.app.vault.LoginSweeps.sweepLeftoverLogins;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.Credential;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.agent.api.LoginFlow;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.HostVaultConnection;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.vault.oauth.TokenPurchase;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * Runs an agent's own login, in a throwaway container, and puts what it produces in the vault.
 *
 * <p><strong>Why this has to exist.</strong> An agent's tooling is installed into the task image,
 * not onto the node - {@code porelo-agent-a} puts an agent definition in {@code /usr/libexec} and
 * nothing else. So on a machine that has never had that agent installed by hand there is no binary
 * to log in with, and {@code porelo vault put <provider> --type oauth} asks for a value with no
 * source. That was reported by somebody following the getting-started guide on a clean machine.
 *
 * <p><strong>Why a container rather than the node.</strong> The image already contains the agent,
 * because Porelo built it. Installing the agent on the node as well would mean two copies that can
 * differ, and the one somebody logs in with would not be the one that runs.
 *
 * <p><strong>This is not a task container, and the difference matters.</strong> It carries no
 * Porelo annotation, so none of the hooks fire: no egress ruleset, no resolver, no clearance
 * watcher, no broker socket and no vault. It has ordinary network access for the seconds a login
 * takes, and is removed afterwards. A task container is the opposite in every one of those respects
 * - the provider's own host is denied there precisely so an agent must go through the broker.
 *
 * <p><strong>Porelo does not know how any agent logs in.</strong> The verb comes from the agent's
 * own manifest, and an agent that declares none is answered as unsupported rather than guessed at.
 * Hardcoding one agent's verb would be wrong for every other, which is the same mistake as
 * hardcoding the name of an instructions file.
 */
public final class AgentLogin {

    /** Base image for the login container when nothing else says otherwise. */
    static final String LOGIN_BASE_IMAGE = "ubuntu:24.04";

    /**
     * Home of the user an agent runs as inside the image.
     *
     * <p>The Containerfile creates {@code agent} with a home, and every agent's tooling installs
     * under it. A path a manifest writes with {@code ~} means this one, not the node's.
     */
    static final String AGENT_HOME = "/home/agent";

    /** What happened. */
    public enum Outcome {

        /** Logged in, and the credential is in the vault. */
        STORED,

        /** What would be run, having run nothing. */
        PREVIEWED,

        /** No agent of that name, or none given and more than one installed. */
        NO_SUCH_AGENT,

        /** The agent does not say how to log in. */
        UNSUPPORTED,

        /** The sign-in needs a local browser redirect, which cannot reach an SSH session. */
        LOOPBACK_OVER_SSH,

        /** The agent does not say where it keeps its credentials, so nothing can be collected. */
        NO_CONFIG_DIRECTORY,

        /**
         * The agent's own program holds an API key on this machine, which can be copied without a
         * sign-in. A subscription sign-in it holds stops nothing: a copy of it is never made.
         */
        ALREADY_SIGNED_IN,

        /** The directory is the agent's own and holds a sign-in that ends: it is never copied. */
        SIGN_IN_INSTEAD,

        /** The login ran and left no credential behind - cancelled, or it failed. */
        NOTHING_TO_COLLECT,

        /** The vault cannot be opened without a passphrase nobody can be asked for here. */
        VAULT_LOCKED,

        /** A sign-in of the same agent runs already on this machine; nothing was started. */
        RUNNING,

        /** The sign-in names a provider this machine cannot keep it under, or the agent none. */
        NO_PROVIDER,

        /** The image could not be built, or the container could not be run. */
        FAILED,

        /**
         * The person ended the login: from its own terminal with Porelo's detach key, or by closing
         * the terminal a window had attached. Its container is removed and nothing was stored.
         */
        CANCELLED
    }

    /** The label a login container names its agent in, so a sweep can tell whose it is. */
    public static final String AGENT_LABEL = "porelo.login.agent";

    /**
     * The agent a login runs for, as much of it as the login needs.
     *
     * @param name The agent's name.
     * @param definition What it declares.
     * @param extractor Reads its sign-in from a directory, as {@code vault import} does.
     */
    public record Signing(
            String name,
            AgentDefinition definition,
            java.util.function.Function<Path, java.util.Optional<Credential>> extractor) {

        /** Refuses a missing piece. */
        public Signing {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(definition, "definition");
            Objects.requireNonNull(extractor, "extractor");
        }
    }

    /**
     * The agents installed on this machine, open for as long as a sign-in runs with one of them: an
     * agent is a process, and its extractor reads the sign-in at the end.
     */
    public interface Agents extends AutoCloseable {

        /**
         * Finds an installed agent.
         *
         * @param name The agent's name.
         * @return The agent as a sign-in needs it, or empty when none of that name is installed.
         */
        java.util.Optional<Signing> find(String name);

        /**
         * Returns the installed agents' names.
         *
         * @return The names.
         */
        List<String> names();

        /** Ends the agents' processes. */
        @Override
        void close();
    }

    /**
     * What a sign-in asks of the vault's file: whether there is one, and whether an opener still
     * opens it. Nothing read from it is handed out.
     */
    public interface Vault {

        /**
         * Says whether this machine has a vault.
         *
         * @return {@code true} when it has one.
         */
        boolean exists();

        /**
         * Says whether a passphrase opens the vault, rather than only shares.
         *
         * @return {@code true} when it has a passphrase slot.
         */
        boolean hasPassphrase();

        /**
         * Reads the vault's slots, which needs no opener.
         *
         * @throws org.fuin.porelo.vault.VaultException When the file cannot be read.
         */
        void slots();

        /**
         * Opens the vault with an opener and forgets what it read.
         *
         * @param opener What opens it.
         * @throws org.fuin.porelo.vault.VaultException When it does not open it.
         */
        void read(VaultFile.Opener opener);
    }

    /** What opens the vault, reached only through the context's opener methods. */
    public interface Opening {

        /**
         * Returns whatever opens the vault without asking anybody.
         *
         * @return An opener, or empty when the vault is shut.
         */
        java.util.Optional<VaultFile.Opener> opener();

        /**
         * What opens the vault at a terminal: a kept passphrase or a share, then a prompt.
         *
         * <p>A passphrase typed here opens the vault as 'porelo vault unlock' does, until the
         * machine restarts: opened for this command only, the daemon and a window waiting on the
         * sign-in read the agent's credential as locked away right after it was stored (the
         * operator's decision, 2026-11-09).
         *
         * @param out Where a wrong passphrase is said.
         * @return An opener, or empty when the vault is shut and stays shut.
         */
        java.util.Optional<VaultFile.Opener> atTerminal(PrintWriter out);

        /**
         * Returns whatever opens the vault, asking a person for the passphrase when it is shut, and
         * unlocking it as 'porelo vault unlock' does.
         *
         * @param err Where a wrong passphrase is said.
         * @return An opener, or empty when the vault is shut and stays shut.
         */
        java.util.Optional<VaultFile.Opener> unlocking(PrintWriter err);
    }

    /**
     * Asks a sign-in's token endpoint, over one client: picks the client a sign-in names candidates
     * for, and buys a token with a refresh token.
     */
    public interface TokenAsking {

        /**
         * Returns the credential to keep, its client picked where it names candidates.
         *
         * @param value What the agent's sign-in left.
         * @param clock What time it is.
         * @param limits The factors each purchase's time limits follow.
         * @return The credential to keep.
         * @throws RuntimeException {@code ClientPick.NoPair} when no pair is answered with a token.
         */
        Credential pick(Credential value, java.time.Clock clock, LimitFactors limits);

        /**
         * Returns a purchase of a token with a refresh token.
         *
         * @param refresh What the token is bought with.
         * @param clock What time it is.
         * @return The purchase, which asks nothing until its token is asked for.
         */
        TokenPurchase purchase(TokenPurchase.Refresh refresh, java.time.Clock clock);
    }

    /**
     * What a sign-in is made of.
     *
     * @param agents Opens the installed agents, for as long as a sign-in runs.
     * @param vault Whether there is a vault, and whether an opener opens it.
     * @param opening What opens the vault.
     * @param runtime The container runtime, acquired where a sign-in starts its containers.
     * @param tokens A provider's token endpoint by the provider's name, its client made where a
     *     sign-in first asks it.
     */
    public record Parts(
            java.util.function.Supplier<Agents> agents,
            Vault vault,
            Opening opening,
            java.util.function.Supplier<org.fuin.porelo.runtime.container.ContainerRuntime> runtime,
            java.util.function.Function<String, TokenAsking> tokens) {

        /** Refuses a missing part. */
        public Parts {
            Objects.requireNonNull(agents, "agents");
            Objects.requireNonNull(vault, "vault");
            Objects.requireNonNull(opening, "opening");
            Objects.requireNonNull(runtime, "runtime");
            Objects.requireNonNull(tokens, "tokens");
        }

        /**
         * Returns a machine's parts: its installed agents, its vault file and the context's opener
         * methods, its container runtime, and a client that trusts what the account trusts.
         *
         * @param context The machine.
         * @return The parts.
         */
        public static Parts of(final PoreloContext context) {
            return new Parts(
                    () -> installed(context.agents()),
                    vaultOf(context),
                    openingOf(context),
                    context::runtime,
                    provider ->
                            over(
                                    new org.fuin.porelo.vault.oauth.OAuthHttp(
                                            VaultAuthorizing.http(context), provider)));
        }
    }

    private final PoreloContext context;

    private final Parts parts;

    /**
     * Constructor with what a sign-in is made of. Package-private: its parts decide where a token
     * goes and which vault and opener a sign-in trusts, so main code of another module builds it
     * only through {@link #of(PoreloContext)}, and a test reaches it through its package.
     *
     * @param context The machine: its paths, limits, providers, images and terminal.
     * @param parts The agents, the vault, its opening, the runtime and the token endpoint.
     */
    AgentLogin(final PoreloContext context, final Parts parts) {
        this.context = Objects.requireNonNull(context, "context");
        this.parts = Objects.requireNonNull(parts, "parts");
    }

    /**
     * Returns the sign-in of a machine, made of its own parts.
     *
     * @param context The machine.
     * @return The sign-in.
     */
    public static AgentLogin of(final PoreloContext context) {
        return new AgentLogin(context, Parts.of(context));
    }

    /** The installed agents, each as a sign-in needs it. */
    private static Agents installed(final InstalledAgents agents) {
        return new Agents() {
            @Override
            public java.util.Optional<Signing> find(final String name) {
                return agents.find(name)
                        .map(
                                agent ->
                                        new Signing(
                                                agent.name(),
                                                agent.definition(),
                                                agent::extractCredential));
            }

            @Override
            public List<String> names() {
                return agents.names();
            }

            @Override
            public void close() {
                agents.close();
            }
        };
    }

    /** The machine's vault file, looked up anew at each question as the context hands it out. */
    private static Vault vaultOf(final PoreloContext context) {
        return new Vault() {
            @Override
            public boolean exists() {
                return context.vault().exists();
            }

            @Override
            public boolean hasPassphrase() {
                return context.vault().hasPassphrase();
            }

            @Override
            public void slots() {
                context.vault().slots();
            }

            @Override
            public void read(final VaultFile.Opener opener) {
                context.vault().read(opener);
            }
        };
    }

    /** The context's opener methods. */
    private static Opening openingOf(final PoreloContext context) {
        return new Opening() {
            @Override
            public java.util.Optional<VaultFile.Opener> opener() {
                return context.opener();
            }

            @Override
            public java.util.Optional<VaultFile.Opener> atTerminal(final PrintWriter out) {
                context.openIfShut(true, true, out);
                return context.opener();
            }

            @Override
            public java.util.Optional<VaultFile.Opener> unlocking(final PrintWriter err) {
                return context.openerAsking(true, err);
            }
        };
    }

    /** Asks a token endpoint over one client. */
    private static TokenAsking over(final org.fuin.porelo.vault.oauth.OAuthHttp http) {
        return new TokenAsking() {
            @Override
            public Credential pick(
                    final Credential value,
                    final java.time.Clock clock,
                    final LimitFactors limits) {
                return ClientPick.pick(value, http, clock, limits);
            }

            @Override
            public TokenPurchase purchase(
                    final TokenPurchase.Refresh refresh, final java.time.Clock clock) {
                return new TokenPurchase(refresh, http, clock);
            }
        };
    }

    /**
     * How a login runs detached, for a window to attach to.
     *
     * @param started Told the container's name once it runs.
     * @param limit How long it may run: one nobody finishes is stopped then, and its lock freed.
     * @param attached Says whether a terminal is attached to the container of that name now.
     */
    record Detached(
            java.util.function.Consumer<String> started,
            java.time.Duration limit,
            java.util.function.Predicate<String> attached) {}

    /** Runs the login once the preflight passed, with the vault's opener taken at its start. */
    @FunctionalInterface
    interface Launch {

        /**
         * Runs it.
         *
         * @param command The agent's login command.
         * @param configDirectory Where the agent keeps its sign-in, as it declares it.
         * @param opener What opens the vault, taken before the login started.
         * @param note What the person is told about the sign-in the agent's own program holds, or
         *     {@code null} when it holds none.
         * @return What happened.
         */
        Result run(
                List<String> command,
                String configDirectory,
                org.fuin.porelo.vault.VaultFile.Opener opener,
                @Nullable String note);
    }

    /**
     * What a login did.
     *
     * @param outcome What happened.
     * @param name The vault key it was stored under, or "".
     * @param type The kind of credential, or "".
     * @param length How many characters arrived, so a caller can show that it worked without
     *     showing what worked. Zero when nothing was stored.
     * @param detail Why it failed, or "".
     */
    public record Result(Outcome outcome, String name, String type, int length, String detail) {

        /** Without the length, which is for the credential's owner and not for a line. */
        @Override
        public String toString() {
            return "Result[" + outcome + ", " + name + ", " + type + "]";
        }
    }

    static Result failed(Outcome outcome, String detail) {
        return new Result(outcome, "", "", 0, detail);
    }

    /**
     * Says why a token endpoint given for a stand-in cannot be one, or {@code null} when it can.
     *
     * <p>Only plain {@code http} to a literal loopback address: the person's own command line may
     * point a renewal at a stand-in on this machine, never at another host, which would then
     * receive the refresh token.
     *
     * @param url The endpoint as given.
     * @return The refusal, or {@code null}.
     */
    public static @Nullable String standInTokenUrl(final String url) {
        return LoginStore.standInTokenUrl(url);
    }

    /**
     * Keeps a sign-in read from a directory as a sign-in made here is kept: renewable, its refresh
     * token hidden as {@code grant/<key>}.
     *
     * <p>The directory is a copy made for the run, never the host agent's own, so renewing it
     * rotates nothing anybody else holds; {@code vault import} is what reads the host agent's.
     *
     * @param context The machine.
     * @param way What opens the vault.
     * @param key The provider's name.
     * @param found What the agent's extractor read there.
     * @param tokenUrl A stand-in's token endpoint replacing the agent's, or {@code null}.
     * @param kept The attributes the provider sends beside the token.
     * @param directory Where it was read, for the refusal.
     * @param http How the token endpoint is asked, where a client secret is to be picked.
     * @return What happened.
     */
    public static Result keepFrom(
            final PoreloContext context,
            final org.fuin.porelo.vault.VaultFile.Opener way,
            final String key,
            final java.util.Optional<Credential> found,
            final @Nullable String tokenUrl,
            final java.util.Set<String> kept,
            final Path directory,
            final org.fuin.porelo.forge.http.Http http) {
        return LoginStore.keepFrom(
                context,
                way,
                key,
                found,
                tokenUrl,
                kept,
                directory,
                over(new org.fuin.porelo.vault.oauth.OAuthHttp(http, key)));
    }

    /**
     * Keeps a sign-in as {@link #keepFrom(PoreloContext, org.fuin.porelo.vault.VaultFile.Opener,
     * String, java.util.Optional, String, java.util.Set, Path, org.fuin.porelo.forge.http.Http)}
     * does, picking its client within the time limits the account's factors make.
     *
     * @param context The machine.
     * @param way How the vault is opened.
     * @param key The provider's name.
     * @param found What the agent left.
     * @param tokenUrl A stand-in's token endpoint replacing the agent's, or {@code null}.
     * @param kept The attributes the provider sends beside the token.
     * @param directory Where it was read, for the refusal.
     * @param http How the token endpoint is asked.
     * @param limits The factors.
     * @return What happened.
     */
    static Result keepFrom(
            final PoreloContext context,
            final org.fuin.porelo.vault.VaultFile.Opener way,
            final String key,
            final java.util.Optional<Credential> found,
            final @Nullable String tokenUrl,
            final java.util.Set<String> kept,
            final Path directory,
            final org.fuin.porelo.forge.http.Http http,
            final org.fuin.porelo.wire.LimitFactors limits) {
        return LoginStore.keepFrom(
                context,
                way,
                key,
                found,
                tokenUrl,
                kept,
                directory,
                over(new org.fuin.porelo.vault.oauth.OAuthHttp(http, key)),
                limits);
    }

    /**
     * Reads an agent's sign-in from a directory through its own extractor and keeps it, without a
     * sign-in and without a person.
     *
     * @param context The machine.
     * @param agentName Which agent, or {@code null} for the only one installed.
     * @param directory Where the sign-in's files are.
     * @param tokenUrl A stand-in's token endpoint replacing the agent's, or {@code null}.
     * @return What happened.
     */
    public static Result fromDirectory(
            final PoreloContext context,
            final @Nullable String agentName,
            final Path directory,
            final @Nullable String tokenUrl) {
        return of(context).fromDirectory(agentName, directory, tokenUrl);
    }

    /**
     * Reads an agent's sign-in from a directory through its own extractor and keeps it, as {@link
     * #fromDirectory(PoreloContext, String, Path, String)} does, with this sign-in's parts.
     *
     * @param agentName Which agent, or {@code null} for the only one installed.
     * @param directory Where the sign-in's files are.
     * @param tokenUrl A stand-in's token endpoint replacing the agent's, or {@code null}.
     * @return What happened.
     */
    public Result fromDirectory(
            final @Nullable String agentName,
            final Path directory,
            final @Nullable String tokenUrl) {
        return new LoginStore(context, parts).fromDirectory(agentName, directory, tokenUrl);
    }

    /**
     * The project a login image is built from.
     *
     * <p>Not a real project and never registered as one: it exists so the image builder has
     * something to build from. Offline, because nothing about this image is a task and no egress
     * set applies to it - the container it produces is run without any of Porelo's networking.
     *
     * @return A project describing the login image.
     */
    static Project loginProject() {
        return Project.builder()
                .name("porelo-login")
                .description("Throwaway image for an agent login")
                .securityClass(SecurityClass.OFFLINE)
                .baseImage(LOGIN_BASE_IMAGE)
                .imageSnippet(null)
                .build();
    }

    /**
     * Logs in with an agent and stores what it produced.
     *
     * @param context The machine.
     * @param agentName Which agent, or {@code null} for the only one installed.
     * @param dryRun Says what it would run and runs nothing.
     * @param out Where progress goes.
     * @return What happened.
     */
    public static Result login(
            PoreloContext context,
            @Nullable String agentName,
            boolean dryRun,
            boolean force,
            PrintWriter out) {
        return of(context).login(agentName, dryRun, force, out);
    }

    /**
     * Logs in with an agent and stores what it produced, as {@link #login(PoreloContext, String,
     * boolean, boolean, PrintWriter)} does, with this sign-in's parts.
     *
     * @param agentName Which agent, or {@code null} for the only one installed.
     * @param dryRun Says what it would run and runs nothing.
     * @param force Signs in although the agent's own program holds an API key on this machine.
     * @param out Where progress goes.
     * @return What happened.
     */
    public Result login(
            final @Nullable String agentName,
            final boolean dryRun,
            final boolean force,
            final PrintWriter out) {

        final String lacking = lackingRole();
        if (lacking != null) {
            return failed(Outcome.FAILED, lacking);
        }
        try (Agents agents = parts.agents().get()) {

            final java.util.Optional<Signing> found =
                    agentName != null
                            ? agents.find(agentName)
                            : agents.names().size() == 1
                                    ? agents.find(agents.names().getFirst())
                                    : java.util.Optional.empty();
            if (found.isEmpty()) {
                return failed(
                        Outcome.NO_SUCH_AGENT,
                        "no such agent; installed: " + String.join(", ", agents.names()));
            }
            final Signing signing = found.get();

            return login(
                    signing.definition(),
                    dryRun,
                    force,
                    false,
                    out,
                    directory -> signing.extractor().apply(directory).map(Credential::type),
                    () -> parts.opening().atTerminal(out),
                    (command, directory, opener, note) ->
                            new LoginRun(context, parts)
                                    .run(signing, command, directory, opener, note, null, out));
        } catch (RuntimeException ex) {
            return failed(Outcome.FAILED, String.valueOf(ex.getMessage()));
        }
    }

    /**
     * Signs an agent in with its login running detached, for a window to attach to, and returns
     * once the login has ended and what it made is stored.
     *
     * <p>The login runs in the foreground of the container's terminal under {@link
     * LoginRun#holding}, which keeps the container until what the login wrote is collected and
     * offers no shell; the container is removed then. It is no task: it runs on the machine's own
     * network, with the credential being made inside it, so nothing that lists, watches or attaches
     * to tasks may see it.
     *
     * @param context The machine.
     * @param agentName Which agent.
     * @param force Signs in although the agent's own program holds an API key on this machine.
     * @param remote Whether the person asking reaches this machine from another one, where a
     *     redirect to this machine cannot reach their browser.
     * @param started Told the container's name once the login runs, so a window can attach.
     * @param out Where progress goes.
     * @return What happened.
     */
    public static Result signIn(
            final PoreloContext context,
            final String agentName,
            final boolean force,
            final boolean remote,
            final java.util.function.Consumer<String> started,
            final PrintWriter out) {
        return of(context).signIn(agentName, force, remote, started, out);
    }

    /**
     * Signs an agent in with its login running detached, as {@link #signIn(PoreloContext, String,
     * boolean, boolean, java.util.function.Consumer, PrintWriter)} does, with this sign-in's parts.
     *
     * @param agentName Which agent.
     * @param force Signs in although the agent's own program holds an API key on this machine.
     * @param remote Whether the person asking reaches this machine from another one.
     * @param started Told the container's name once the login runs, so a window can attach.
     * @param out Where progress goes.
     * @return What happened.
     */
    public Result signIn(
            final String agentName,
            final boolean force,
            final boolean remote,
            final java.util.function.Consumer<String> started,
            final PrintWriter out) {
        final String lacking = lackingRole();
        if (lacking != null) {
            return failed(Outcome.FAILED, lacking);
        }
        try (Agents agents = parts.agents().get()) {
            final java.util.Optional<Signing> found = agents.find(agentName);
            if (found.isEmpty()) {
                return failed(
                        Outcome.NO_SUCH_AGENT,
                        "no such agent; installed: " + String.join(", ", agents.names()));
            }
            final Signing signing = found.get();
            return login(
                    signing.definition(),
                    false,
                    force,
                    remote,
                    out,
                    directory -> signing.extractor().apply(directory).map(Credential::type),
                    parts.opening()::opener,
                    (command, directory, opener, note) ->
                            new LoginRun(context, parts)
                                    .run(
                                            signing,
                                            command,
                                            directory,
                                            opener,
                                            note,
                                            new Detached(
                                                    started,
                                                    context.limits()
                                                            .services(AgentSignInRuns.LIMIT),
                                                    LoginTerminal::attached),
                                            out));
        } catch (RuntimeException ex) {
            return failed(Outcome.FAILED, String.valueOf(ex.getMessage()));
        }
    }

    /** Says which role of this sign-in's runtime a login lacks, as {@link #lackingRole} does. */
    private @Nullable String lackingRole() {
        final org.fuin.porelo.runtime.container.ContainerRuntime runtime = parts.runtime().get();
        return lackingRole(runtime.images(), runtime.host());
    }

    /**
     * Says which role of the container runtime a login needs and this machine's runtime lacks:
     * asked first, before a lock, a sweep or the vault, since a login builds its image and runs its
     * container on this machine's terminal.
     *
     * @param images The runtime's images, where it has them.
     * @param host The runtime's host, where it has one.
     * @return The refusal, naming the role, or {@code null} when the runtime has both.
     */
    public static @Nullable String lackingRole(
            final java.util.Optional<org.fuin.porelo.runtime.container.TaskImages> images,
            final java.util.Optional<org.fuin.porelo.runtime.container.RuntimeHost> host) {
        if (images.isEmpty()) {
            return org.fuin.porelo.app.base.RuntimeRole.IMAGES.refusal("a login");
        }
        if (host.isEmpty()) {
            return org.fuin.porelo.app.base.RuntimeRole.HOST.refusal("a login");
        }
        return null;
    }

    /**
     * Returns the lock a sign-in of an agent holds while it runs: one sign-in per agent on a
     * machine.
     *
     * @param context The machine.
     * @param agent The agent, a name a file can carry.
     * @return The lock file.
     */
    public static Path lockFile(final PoreloContext context, final String agent) {
        return context.paths().xdg().state().resolve("logins").resolve(agent + ".lock");
    }

    /**
     * Returns where a running sign-in says its container's name, beside its lock.
     *
     * @param context The machine.
     * @param agent The agent, a name a file can carry.
     * @return The file.
     */
    public static Path containerFile(final PoreloContext context, final String agent) {
        return context.paths().xdg().state().resolve("logins").resolve(agent + ".container");
    }

    /**
     * Says whether a name can be part of a lock file's name without leaving its directory.
     *
     * @param agent The name.
     * @return {@code true} when it can.
     */
    static boolean ownName(final String agent) {
        return agent.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    }

    /**
     * Returns the container of a sign-in of this agent that runs on this machine now, from this
     * process or another, found by its lock.
     *
     * @param context The machine.
     * @param agent The agent.
     * @return Empty when none runs; the container's name, or "" while it has none yet.
     */
    public static java.util.Optional<String> running(
            final PoreloContext context, final String agent) {
        if (!ownName(agent) || FileLocks.free(lockFile(context, agent))) {
            return java.util.Optional.empty();
        }
        try {
            return java.util.Optional.of(Files.readString(containerFile(context, agent)).strip());
        } catch (java.io.IOException ex) {
            return java.util.Optional.of("");
        }
    }

    /**
     * Says whether an opener opens the vault now: a stale passphrase or a revoked share does not.
     */
    private boolean opens(final org.fuin.porelo.vault.VaultFile.Opener opener) {
        try {
            parts.vault().read(opener);
            return true;
        } catch (org.fuin.porelo.vault.VaultException ex) {
            return false;
        }
    }

    /**
     * Says whether a store failed because the vault was locked meanwhile, as 'porelo vault status'
     * tells shut from broken: the file still reads, porelod answered, and what opened it before no
     * longer does. A vault gone or damaged, a daemon not answering, or an interrupted wait is not a
     * lock, and is said as itself.
     *
     * @param vault The vault's file.
     * @param way What opened it before the store.
     * @return {@code true} when it was locked meanwhile.
     */
    static boolean lockedMeanwhile(
            final Vault vault, final org.fuin.porelo.vault.VaultFile.Opener way) {
        if (Thread.currentThread().isInterrupted() || !vault.exists()) {
            return false;
        }
        try {
            vault.slots();
        } catch (final org.fuin.porelo.vault.VaultException ex) {
            return false;
        }
        try {
            vault.read(way);
            return false;
        } catch (final HostVaultConnection.Unreachable ex) {
            return false;
        } catch (final org.fuin.porelo.vault.VaultException ex) {
            return true;
        }
    }

    /** Runs the sign-in preflight before asking the vault or launching anything. */
    Result login(
            AgentDefinition definition,
            boolean dryRun,
            boolean force,
            boolean remote,
            PrintWriter out,
            java.util.function.Function<Path, java.util.Optional<String>> heldKind,
            java.util.function.Supplier<java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener>>
                    opening,
            Launch launch) {
        final List<String> loginArguments = definition.loginArguments();
        // Null, not empty: an agent whose login is "just run me" declares 'arguments: []', and
        // treating that as "cannot log in" would refuse the commonest shape.
        if (loginArguments == null) {
            return failed(
                    Outcome.UNSUPPORTED,
                    "'"
                            + definition.name()
                            + "' does not say how to log"
                            + " in, so there is nothing to run. Store its credential with"
                            + " 'porelo vault put', or import an API key it already holds");
        }
        if (loopbackOverSsh(context, definition)
                || remote && definition.loginFlow() == LoginFlow.LOOPBACK) {
            return failed(
                    Outcome.LOOPBACK_OVER_SSH,
                    "'"
                            + definition.name()
                            + "' needs a browser redirect to this machine, so it cannot sign in"
                            + " over SSH. Sign in at that machine itself");
        }
        final String configDirectory = definition.configDirectory();
        if (configDirectory == null) {
            return failed(
                    Outcome.NO_CONFIG_DIRECTORY,
                    "'"
                            + definition.name()
                            + "' does not say"
                            + " where it keeps its credentials, so nothing could be collected"
                            + " afterwards");
        }

        // Checked before anything is built, with the extractor 'vault import' uses. A key is copied
        // rather than signed in for; a sign-in that ends is not, so the login goes on.
        final String kind = held(configDirectory, force, heldKind);
        final boolean key = org.fuin.porelo.app.model.ProviderCredentials.API_KEY.equals(kind);
        if (key && !force) {
            return failed(
                    Outcome.ALREADY_SIGNED_IN,
                    "'"
                            + definition.name()
                            + "' already holds an API key on this machine. Copy it with 'porelo"
                            + " vault import "
                            + definition.name()
                            + "', which logs in nowhere - or pass --force to sign in all the same");
        }
        // Whether a second sign-in ends the first is the provider's business.
        final String note =
                kind == null || key
                        ? null
                        : "'"
                                + definition.name()
                                + "' is signed in on this machine outside Porelo too; this new"
                                + " sign-in may end that one";

        final List<String> command = new ArrayList<>(List.of(definition.binary()));
        command.addAll(loginArguments);
        out.println("agent     " + definition.name());
        out.println("runs      " + String.join(" ", command));
        out.println(
                "where     a throwaway container with ordinary network access - no egress"
                        + " ruleset, no broker, no vault");
        if (note != null) {
            out.println("note      " + note);
        }
        if (dryRun) {
            out.println("previewed nothing was built or run");
            out.flush();
            return new Result(Outcome.PREVIEWED, "", "", 0, "");
        }
        out.flush();

        final String agent = definition.name();
        if (!ownName(agent)) {
            return failed(
                    Outcome.FAILED,
                    "'" + agent + "' is not a name a sign-in's lock can carry - nothing was run");
        }
        final java.util.Optional<Result> held;
        try {
            // Not queued behind a running one: that one is the person's, and a second login would
            // be a second authorization.
            held =
                    FileLocks.holdingIfFree(
                            lockFile(context, agent),
                            context.limits(),
                            () ->
                                    locked(
                                            agent,
                                            command,
                                            configDirectory,
                                            note,
                                            out,
                                            opening,
                                            launch));
        } catch (java.io.IOException ex) {
            return failed(
                    Outcome.FAILED, "the sign-in's lock could not be taken: " + ex.getMessage());
        }
        if (held.isPresent()) {
            return held.get();
        }
        final String container = running(context, agent).orElse("");
        return failed(
                Outcome.RUNNING,
                "a sign-in of '"
                        + agent
                        + "' runs already on this machine"
                        + (container.isEmpty() ? "" : ", in " + container)
                        + " - finish that one; nothing was started");
    }

    /** The kind of what the agent's own program holds here, or {@code null} for nothing. */
    private static @Nullable String held(
            final String configDirectory,
            final boolean force,
            final java.util.function.Function<Path, java.util.Optional<String>> heldKind) {
        final Path onThisNode = VaultImportCommand.expand(configDirectory);
        if (!Files.isDirectory(onThisNode)) {
            return null;
        }
        try {
            return heldKind.apply(onThisNode).orElse(null);
        } catch (RuntimeException ex) {
            if (force) {
                // A forced sign-in does not depend on what can be read here.
                return null;
            }
            throw ex;
        }
    }

    /** The part of a login that runs holding its agent's lock. */
    private Result locked(
            final String agent,
            final List<String> command,
            final String configDirectory,
            final @Nullable String note,
            final PrintWriter out,
            final java.util.function.Supplier<
                            java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener>>
                    opening,
            final Launch launch) {
        // Before anything expensive, and after every refusal. A login container is never reused -
        // the name carries the millisecond it was made - so one still on the machine whose
        // sign-in no longer runs is litter, and the teardown at the end cannot have covered every
        // way a login ends: a kill leaves nothing a chance to run. The login *image* is the
        // expensive part and is deliberately kept.
        try {
            // What a killed sign-in named is not this one's container.
            Files.deleteIfExists(containerFile(context, agent));
        } catch (java.io.IOException ex) {
            return failed(
                    Outcome.FAILED,
                    "an earlier sign-in's container name could not be removed: " + ex.getMessage());
        }
        sweepLeftoverLogins(context, parts.runtime(), agent, out);
        final Path inMemory = copiesBase(context);
        if (Files.isDirectory(inMemory)) {
            sweepLeftoverCopies(inMemory, out);
        }
        // Where a binary before this one made them.
        sweepLeftoverCopies(Path.of(System.getProperty("java.io.tmpdir")), out);

        // Asked once, before the login and under its lock, and kept to store with: a person who
        // signed in and was then told the vault is locked had to sign in again, and a 'vault
        // lock' while the login ran dropped what they had just made.
        final java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> opener =
                parts.vault().exists() ? opening.get() : java.util.Optional.empty();
        if (opener.isPresent() && !opens(opener.get())) {
            return failed(
                    Outcome.VAULT_LOCKED,
                    "what this account keeps does not open the vault, so nothing was run: what the"
                            + " login produced could not be stored - 'porelo vault unlock' and run"
                            + " this again");
        }
        if (opener.isEmpty()) {
            return failed(
                    Outcome.VAULT_LOCKED,
                    parts.vault().exists()
                            ? "the vault is locked, so nothing was run: what the login produced"
                                    + " could not be stored - 'porelo vault unlock' and run this"
                                    + " again"
                            : "there is no vault, so nothing was run: what the login produced"
                                    + " could not be stored - 'porelo vault init' first");
        }
        return launch.run(command, configDirectory, opener.get(), note);
    }

    /**
     * Returns whether {@code porelo vault login} can sign this agent in from here: it declares a
     * login, and that login is not a redirect to this machine asked for over SSH.
     *
     * <p>For every place that names the login as the way out: one it would refuse is no way out,
     * and a login over a container runtime without its image or host role is refused.
     *
     * @param context The machine.
     * @param definition The agent.
     * @return {@code true} when the login can run here.
     */
    public static boolean signsInHere(PoreloContext context, AgentDefinition definition) {
        return definition.loginArguments() != null
                && !loopbackOverSsh(context, definition)
                && lackingRole(context.images(), context.host()) == null;
    }

    /**
     * Returns whether {@code porelo vault login} can sign this agent in from here, by its name.
     *
     * @param context The machine.
     * @param agentName The agent.
     * @return {@code true} when it is installed and its login can run here.
     */
    public static boolean signsInHere(PoreloContext context, String agentName) {
        return of(context).signsInHere(agentName);
    }

    /**
     * Returns whether {@code porelo vault login} can sign this agent in from here, by its name, as
     * {@link #signsInHere(PoreloContext, String)} does, with this sign-in's agents.
     *
     * @param agentName The agent.
     * @return {@code true} when it is installed and its login can run here.
     */
    public boolean signsInHere(final String agentName) {
        try (Agents agents = parts.agents().get()) {
            return agents.find(agentName)
                    .map(agent -> signsInHere(context, agent.definition()))
                    .orElse(false);
        }
    }
}
