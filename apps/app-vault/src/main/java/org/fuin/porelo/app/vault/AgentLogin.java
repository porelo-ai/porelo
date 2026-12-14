package org.fuin.porelo.app.vault;

import static org.fuin.porelo.app.vault.LoginRun.loopbackOverSsh;
import static org.fuin.porelo.app.vault.LoginRun.run;
import static org.fuin.porelo.app.vault.LoginSweeps.copiesBase;
import static org.fuin.porelo.app.vault.LoginSweeps.sweepLeftoverCopies;
import static org.fuin.porelo.app.vault.LoginSweeps.sweepLeftoverLogins;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.Credential;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.LoginFlow;
import org.fuin.porelo.app.base.FileLocks;
import org.fuin.porelo.app.base.HostVaultConnection;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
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
         * The agent is already signed in on this machine, so logging in again would be a second
         * authorization rather than a first.
         */
        ALREADY_SIGNED_IN,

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
         * The person ended the login from its own terminal, with Porelo's detach key: its container
         * is removed and nothing was stored.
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
    record Signing(
            String name,
            AgentDefinition definition,
            java.util.function.Function<Path, java.util.Optional<Credential>> extractor) {}

    /**
     * How a login runs detached, for a window to attach to.
     *
     * @param started Told the container's name once it runs.
     * @param limit How long it may run: one nobody finishes is stopped then, and its lock freed.
     */
    record Detached(java.util.function.Consumer<String> started, java.time.Duration limit) {}

    /** Runs the login once the preflight passed, with the vault's opener taken at its start. */
    @FunctionalInterface
    interface Launch {

        /**
         * Runs it.
         *
         * @param command The agent's login command.
         * @param configDirectory Where the agent keeps its sign-in, as it declares it.
         * @param opener What opens the vault, taken before the login started.
         * @return What happened.
         */
        Result run(
                List<String> command,
                String configDirectory,
                org.fuin.porelo.vault.VaultFile.Opener opener);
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

    private AgentLogin() {
        throw new UnsupportedOperationException("Utility class");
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
            final java.net.http.HttpClient http) {
        return LoginStore.keepFrom(context, way, key, found, tokenUrl, kept, directory, http);
    }

    /**
     * Keeps a sign-in as {@link #keepFrom(PoreloContext, org.fuin.porelo.vault.VaultFile.Opener,
     * String, java.util.Optional, String, java.util.Set, Path, java.net.http.HttpClient)} does,
     * picking its client within the time limits the account's factors make.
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
            final java.net.http.HttpClient http,
            final org.fuin.porelo.wire.LimitFactors limits) {
        return LoginStore.keepFrom(
                context, way, key, found, tokenUrl, kept, directory, http, limits);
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
        return LoginStore.fromDirectory(context, agentName, directory, tokenUrl);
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

        try (var agents = context.agents()) {

            final java.util.Optional<InstalledAgent> found =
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
            final InstalledAgent agent = found.get();
            final Signing signing =
                    new Signing(agent.name(), agent.definition(), agent::extractCredential);

            return login(
                    context,
                    agent.definition(),
                    dryRun,
                    force,
                    false,
                    out,
                    directory -> agent.extractCredential(directory).isPresent(),
                    () -> opening(context, out),
                    (command, directory, opener) ->
                            run(
                                    context,
                                    context::runtime,
                                    signing,
                                    command,
                                    directory,
                                    opener,
                                    null,
                                    out));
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
     * @param force Signs in again although the machine's own agent directory holds a sign-in.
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
        try (var agents = context.agents()) {
            final java.util.Optional<InstalledAgent> found = agents.find(agentName);
            if (found.isEmpty()) {
                return failed(
                        Outcome.NO_SUCH_AGENT,
                        "no such agent; installed: " + String.join(", ", agents.names()));
            }
            final InstalledAgent agent = found.get();
            final Signing signing =
                    new Signing(agent.name(), agent.definition(), agent::extractCredential);
            return login(
                    context,
                    agent.definition(),
                    false,
                    force,
                    remote,
                    out,
                    directory -> agent.extractCredential(directory).isPresent(),
                    context::opener,
                    (command, directory, opener) ->
                            run(
                                    context,
                                    context::runtime,
                                    signing,
                                    command,
                                    directory,
                                    opener,
                                    new Detached(
                                            started,
                                            context.limits().services(AgentSignInRuns.LIMIT)),
                                    out));
        } catch (RuntimeException ex) {
            return failed(Outcome.FAILED, String.valueOf(ex.getMessage()));
        }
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
    private static boolean opens(
            final PoreloContext context, final org.fuin.porelo.vault.VaultFile.Opener opener) {
        try {
            context.vault().read(opener);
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
     */
    static boolean lockedMeanwhile(
            final PoreloContext context, final org.fuin.porelo.vault.VaultFile.Opener way) {
        if (Thread.currentThread().isInterrupted() || !context.vault().exists()) {
            return false;
        }
        try {
            context.vault().slots();
        } catch (final org.fuin.porelo.vault.VaultException ex) {
            return false;
        }
        try {
            context.vault().read(way);
            return false;
        } catch (final HostVaultConnection.Unreachable ex) {
            return false;
        } catch (final org.fuin.porelo.vault.VaultException ex) {
            return true;
        }
    }

    /**
     * What opens the vault at a terminal: a kept passphrase or a share, then a prompt.
     *
     * <p>A passphrase typed here opens the vault as 'porelo vault unlock' does, until the machine
     * restarts: opened for this command only, the daemon and a window waiting on the sign-in read
     * the agent's credential as locked away right after it was stored (the operator's decision,
     * 2026-11-09).
     */
    private static java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> opening(
            final PoreloContext context, final PrintWriter out) {
        context.openIfShut(true, true, out);
        return context.opener();
    }

    /** Runs the sign-in preflight before asking the vault or launching anything. */
    static Result login(
            PoreloContext context,
            AgentDefinition definition,
            boolean dryRun,
            boolean force,
            boolean remote,
            PrintWriter out,
            java.util.function.Predicate<Path> signedIn,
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
                            + " 'porelo vault put', or import one it already holds");
        }
        if (loopbackOverSsh(context, definition)
                || remote && definition.loginFlow() == LoginFlow.LOOPBACK) {
            return failed(
                    Outcome.LOOPBACK_OVER_SSH,
                    "'"
                            + definition.name()
                            + "' needs a browser redirect to this machine, so it cannot sign in"
                            + " over SSH. Run the sign-in on your own desktop");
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

        // Checked before anything is built: a second authorization is not free. Porelo does not
        // touch this machine's copy - the container has its own home - but whether a second one
        // invalidates the first is the provider's business, and somebody who already has a
        // working credential here almost certainly wants to copy it rather than risk that. The
        // same extractor 'vault import' uses answers the question.
        if (!force) {
            final Path onThisNode = VaultImportCommand.expand(configDirectory);
            if (Files.isDirectory(onThisNode) && signedIn.test(onThisNode)) {
                return failed(
                        Outcome.ALREADY_SIGNED_IN,
                        "'"
                                + definition.name()
                                + "' is already"
                                + " signed in on this machine. Copy what it has with 'porelo vault"
                                + " import "
                                + definition.name()
                                + "', which logs in nowhere - or pass"
                                + " --force to authorize again, which may or may not invalidate the"
                                + " credential already here");
            }
        }

        final List<String> command = new ArrayList<>(List.of(definition.binary()));
        command.addAll(loginArguments);
        out.println("agent     " + definition.name());
        out.println("runs      " + String.join(" ", command));
        out.println(
                "where     a throwaway container with ordinary network access - no egress"
                        + " ruleset, no broker, no vault");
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
                                            context,
                                            agent,
                                            command,
                                            configDirectory,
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

    /** The part of a login that runs holding its agent's lock. */
    private static Result locked(
            final PoreloContext context,
            final String agent,
            final List<String> command,
            final String configDirectory,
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
        sweepLeftoverLogins(context, context::runtime, agent, out);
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
                context.vault().exists() ? opening.get() : java.util.Optional.empty();
        if (opener.isPresent() && !opens(context, opener.get())) {
            return failed(
                    Outcome.VAULT_LOCKED,
                    "what this account keeps does not open the vault, so nothing was run: what the"
                            + " login produced could not be stored - 'porelo vault unlock' and run"
                            + " this again");
        }
        if (opener.isEmpty()) {
            return failed(
                    Outcome.VAULT_LOCKED,
                    context.vault().exists()
                            ? "the vault is locked, so nothing was run: what the login produced"
                                    + " could not be stored - 'porelo vault unlock' and run this"
                                    + " again"
                            : "there is no vault, so nothing was run: what the login produced"
                                    + " could not be stored - 'porelo vault init' first");
        }
        return launch.run(command, configDirectory, opener.get());
    }

    /**
     * Returns whether {@code porelo vault login} can sign this agent in from here: it declares a
     * login, and that login is not a redirect to this machine asked for over SSH.
     *
     * <p>For every place that names the login as the way out: one it would refuse is no way out.
     *
     * @param context The machine.
     * @param definition The agent.
     * @return {@code true} when the login can run here.
     */
    public static boolean signsInHere(PoreloContext context, AgentDefinition definition) {
        return definition.loginArguments() != null && !loopbackOverSsh(context, definition);
    }

    /**
     * Returns whether {@code porelo vault login} can sign this agent in from here, by its name.
     *
     * @param context The machine.
     * @param agentName The agent.
     * @return {@code true} when it is installed and its login can run here.
     */
    public static boolean signsInHere(PoreloContext context, String agentName) {
        try (var agents = context.agents()) {
            return agents.find(agentName)
                    .map(agent -> signsInHere(context, agent.definition()))
                    .orElse(false);
        }
    }
}
