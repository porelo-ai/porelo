package org.fuin.porelo.app.vault;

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
import org.fuin.porelo.app.base.SelectedProvider;
import org.fuin.porelo.app.base.ShellSeconds;
import org.fuin.porelo.app.base.Teardown;
import org.fuin.porelo.app.model.CredentialLifetime;
import org.fuin.porelo.app.model.LoginCredentials;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.supervisor.TokenPurchase;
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

    /**
     * The client a sign-in's token endpoint is asked with, trusting what the account trusts, as the
     * broker's renewals do.
     */
    private static java.net.http.HttpClient tokenHttp(final PoreloContext context) {
        return org.fuin.porelo.core.net.TrustedCertificates.builder(
                        org.fuin.porelo.core.net.TrustedCertificates.file(context.paths().xdg()))
                .connectTimeout(context.limits().services(java.time.Duration.ofSeconds(30)))
                .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
                .build();
    }

    private static Result failed(Outcome outcome, String detail) {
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
        final java.net.URI uri;
        try {
            uri = new java.net.URI(url);
        } catch (java.net.URISyntaxException ex) {
            return "'" + url + "' is not a URL";
        }
        final String host = uri.getHost();
        if (!"http".equals(uri.getScheme()) || host == null || uri.getUserInfo() != null) {
            return "'" + url + "' is not a plain http URL";
        }
        final String literal =
                host.startsWith("[") && host.endsWith("]")
                        ? host.substring(1, host.length() - 1)
                        : host;
        // Exactly the two a renewal will go to over plain http (Grants.secure); any other loopback
        // address passed here was then kept unrenewable while it said renewable.
        if (!"127.0.0.1".equals(literal) && !"::1".equals(literal)) {
            return "'"
                    + host
                    + "' is not 127.0.0.1 or [::1], the loopback addresses a renewal goes to";
        }
        return null;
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
        return keepFrom(
                context,
                way,
                key,
                found,
                tokenUrl,
                kept,
                directory,
                http,
                org.fuin.porelo.wire.LimitFactors.DEFAULT);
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
        if (found.isEmpty()) {
            return failed(
                    Outcome.NOTHING_TO_COLLECT,
                    "no sign-in in " + directory + " - nothing was kept");
        }
        if (tokenUrl != null) {
            final String refused = standInTokenUrl(tokenUrl);
            if (refused != null) {
                return failed(Outcome.FAILED, "--token-url " + refused + " - nothing was kept");
            }
        }
        final Credential read = found.get();
        final Credential pointed;
        if (tokenUrl == null) {
            pointed = read;
        } else {
            final java.util.Map<String, String> attributes =
                    new java.util.LinkedHashMap<>(read.attributes());
            attributes.put(Credential.TOKEN_URL, tokenUrl);
            pointed = new Credential(read.type(), read.secret(), attributes);
        }
        final Credential value;
        try {
            value = ClientPick.pick(pointed, http, java.time.Clock.systemUTC(), limits);
        } catch (final ClientPick.NoPair ex) {
            return failed(Outcome.FAILED, ex.getMessage() + " - nothing was kept");
        }
        final Credential renewed;
        try {
            renewed = renewedIfEnded(context, key, value, http, limits);
        } catch (final TokenPurchase.Ended ex) {
            return failed(
                    Outcome.FAILED,
                    "the sign-in's token has ended and the service no longer honors its refresh"
                            + " token (revoked or expired) - nothing was kept");
        } catch (final RuntimeException | TokenPurchase.Refused ex) {
            return failed(
                    Outcome.FAILED,
                    "the sign-in's token has ended and the token endpoint could not renew it -"
                            + " nothing was kept");
        }
        final org.fuin.porelo.vault.VaultEntry stored =
                LoginCredentials.keep(context, way, key, renewed, true, kept);
        final boolean[] renewable = {LoginCredentials.renewable(stored)};
        final boolean[] endless = {CredentialLifetime.endless(stored, null)};
        // Said as kept, not assumed: a sign-in without a refresh token or a client is kept as it
        // is.
        return new Result(
                Outcome.STORED,
                key,
                value.type(),
                value.secret().length(),
                String.join(
                        "; ",
                        java.util.stream.Stream.of(
                                        renewable[0]
                                                ? ""
                                                : "not renewable: it names no refresh token,"
                                                        + " client or token endpoint",
                                        endless[0] ? CredentialLifetime.DETAIL : "")
                                .filter(each -> !each.isEmpty())
                                .toList()));
    }

    /**
     * Renews a provider's sign-in once when its token has ended and it names what renews it: a
     * record of a provider is never kept ended, so the token is bought before it is kept. Anything
     * else is returned as it is; an ended token with nothing to renew it is refused as expired by
     * keeping it.
     */
    private static Credential renewedIfEnded(
            final PoreloContext context,
            final String key,
            final Credential value,
            final java.net.http.HttpClient http,
            final org.fuin.porelo.wire.LimitFactors limits)
            throws TokenPurchase.Refused {
        final java.time.Clock clock = java.time.Clock.systemUTC();
        final String ends = value.attributes().get(Credential.EXPIRES_AT);
        final String refresh = value.attributes().get(Credential.REFRESH_TOKEN);
        final String url = value.attributes().get(Credential.TOKEN_URL);
        final String client = value.attributes().get(Credential.CLIENT_ID);
        if (context.providers().get(key) == null
                || ends == null
                || !ends.matches("\\d{1,15}")
                || java.time.Instant.ofEpochMilli(Long.parseLong(ends)).isAfter(clock.instant())
                || refresh == null
                || refresh.isBlank()
                || url == null
                || client == null
                || !org.fuin.porelo.supervisor.Grants.secure(url)) {
            return value;
        }
        final String[] rotated = {refresh};
        final TokenPurchase purchase =
                new TokenPurchase(
                                new TokenPurchase.Refresh(
                                        url,
                                        client,
                                        value.attributes().get(Credential.CLIENT_SECRET),
                                        refresh,
                                        next -> rotated[0] = next),
                                http,
                                clock)
                        .limitedBy(limits);
        final String token = purchase.current();
        final java.util.Map<String, String> attributes =
                new java.util.LinkedHashMap<>(value.attributes());
        attributes.put(Credential.REFRESH_TOKEN, rotated[0]);
        attributes.put(
                Credential.EXPIRES_AT,
                Long.toString(purchase.goodUntil().plus(TokenPurchase.MARGIN).toEpochMilli()));
        return new Credential(value.type(), token, attributes);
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
            final SelectedProvider selection =
                    SelectedProvider.choose(context.providers(), agent.definition(), null);
            final String key = selection == null ? agent.name() : selection.name();
            final java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> way = context.opener();
            if (way.isEmpty()) {
                return failed(
                        Outcome.VAULT_LOCKED,
                        "the vault is locked, and nothing here can ask for a passphrase - unlock"
                                + " it first");
            }
            return keepFrom(
                    context,
                    way.get(),
                    key,
                    agent.extractCredential(directory),
                    tokenUrl,
                    LoginCredentials.kept(selection),
                    directory,
                    tokenHttp(context),
                    context.limits());
        } catch (RuntimeException ex) {
            return failed(Outcome.FAILED, String.valueOf(ex.getMessage()));
        }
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
                            run(context, signing, command, directory, opener, null, out));
        } catch (RuntimeException ex) {
            return failed(Outcome.FAILED, String.valueOf(ex.getMessage()));
        }
    }

    /**
     * Signs an agent in with its login running detached, for a window to attach to, and returns
     * once the login has ended and what it made is stored.
     *
     * <p>The login runs in the foreground of the container's terminal under {@link #holding}, which
     * keeps the container until what the login wrote is collected and offers no shell; the
     * container is removed then. It is no task: it runs on the machine's own network, with the
     * credential being made inside it, so nothing that lists, watches or attaches to tasks may see
     * it.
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
    private static boolean lockedMeanwhile(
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
                            + "' needs a browser redirect to this machine, so it cannot sign in over"
                            + " SSH. Run the sign-in on your own desktop");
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
        sweepLeftoverLogins(context, agent, out);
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

    /**
     * Returns the lines that say how the sign-in reaches the person, by the flow the agent
     * declares.
     *
     * @param flow The declared flow, or {@code null} when the agent does not say.
     * @param host This machine's name, for the forward.
     * @return The lines; none for a loopback sign-in, which runs only where the browser is.
     */
    static List<String> hint(@Nullable LoginFlow flow, String host) {
        if (flow == LoginFlow.PASTE_CODE) {
            return List.of(
                    "  * Open the sign-in page in your browser, then paste the returned code here.");
        }
        if (flow == LoginFlow.DEVICE_CODE) {
            return List.of(
                    "  * Open the sign-in page in your browser and enter the device code shown here.");
        }
        if (flow == null) {
            // An agent that does not say how it signs in keeps the advice it always had.
            return List.of(
                    "  * If that machine is not this one, a redirect back to 'localhost' will"
                            + " not reach you. Open a second terminal and forward the port the URL names:",
                    "",
                    "        ssh -L <port>:localhost:<port> " + host,
                    "",
                    "    The container shares this machine's network, so the callback lands"
                            + " here and the forward carries it to your browser.");
        }
        return List.of();
    }

    private static boolean loopbackOverSsh(PoreloContext context, AgentDefinition definition) {
        return definition.loginFlow() == LoginFlow.LOOPBACK
                && context.environment().apply("SSH_CONNECTION") != null;
    }

    /**
     * Builds the login image, runs the agent's login in a container of it, and stores what the
     * login made with the opener taken before it started.
     *
     * @param context The machine.
     * @param agent The agent.
     * @param command The agent's login command.
     * @param configDirectory Where the agent keeps its sign-in, as it declares it.
     * @param opener What opens the vault, taken before the login started.
     * @param detached How it runs detached, or {@code null} to run it in this terminal.
     * @param out Where progress goes.
     * @return What happened.
     */
    static Result run(
            PoreloContext context,
            Signing agent,
            List<String> command,
            String configDirectory,
            org.fuin.porelo.vault.VaultFile.Opener opener,
            @Nullable Detached detached,
            PrintWriter out) {

        final Project project = loginProject();

        org.fuin.porelo.runtime.ImageLayers layers = org.fuin.porelo.runtime.ImageLayers.none();
        layers = layers.and(browserShim(), java.util.List.of());
        // The definition's own layers, so each artifact is fetched on its owner's side of the
        // user switch.
        final org.fuin.porelo.agent.api.ImageLayer own = agent.definition().imageLayer();
        layers = layers.and(own.asRoot(), own.asAgent());

        try {
            if (!context.images().has(project.baseImage())) {
                out.println("loading   " + project.baseImage());
                out.flush();
            }
            // The build below runs on the terminal without a limit, so what it needs is here first.
            context.images().load(project, layers);
        } catch (final RuntimeException ex) {
            return failed(Outcome.FAILED, String.valueOf(ex.getMessage()));
        }
        out.println("building  the login image - minutes the first time, seconds afterwards");
        out.println();
        out.flush();
        final String image = project.imageName();
        try {
            // On this terminal rather than through the runner, which collects the output and hands
            // it over at the end. A build says a great deal while it works and none of it reached
            // anybody: one line, then silence long enough to look like a hang.
            final int built =
                    context.images()
                            .building(
                                    project,
                                    context.paths().tasks().buildContext("porelo-login"),
                                    layers,
                                    org.fuin.porelo.runtime.container.Rebuild.CACHED)
                            .run(context.exec());
            if (built != 0) {
                return failed(
                        Outcome.FAILED,
                        "the login image could not be built - podman exited with " + built);
            }
        } catch (RuntimeException ex) {
            return failed(Outcome.FAILED, "the login image could not be built: " + ex.getMessage());
        }
        out.println();

        // One directory for every copy the login makes, held by its own lock while it runs: a
        // sweep tells what a killed login left from what a running one uses by that lock alone.
        final Path copies;
        try {
            // In $XDG_RUNTIME_DIR, a tmpfs: the copies hold the sign-in in plaintext for their
            // moment, and the system's temporary directory may be on a disk.
            final Path base = copiesBase(context);
            org.fuin.porelo.wire.Directories.create(base);
            copies = Files.createTempDirectory(base, COPIES + "-");
        } catch (java.io.IOException ex) {
            return failed(
                    Outcome.FAILED,
                    "the login's temporary directory could not be made: " + ex.getMessage());
        }
        try {
            return FileLocks.holding(
                    copies.resolve(HELD),
                    () ->
                            runIn(
                                    context,
                                    agent,
                                    command,
                                    configDirectory,
                                    opener,
                                    detached,
                                    out,
                                    image,
                                    copies));
        } catch (java.io.IOException ex) {
            return failed(Outcome.FAILED, String.valueOf(ex.getMessage()));
        } finally {
            deleteTree(copies);
        }
    }

    /**
     * The detach key a login's terminal carries: named, so no {@code containers.conf} changes it.
     * One key, not the same key twice: podman misses a repeated key whose presses arrive in one
     * read, and a person pressing it twice quickly could then not end the login at all.
     */
    static final String DETACH_KEYS = "ctrl-]";

    /** Runs the login container from the image, holding the login's temporary directory. */
    private static Result runIn(
            final PoreloContext context,
            final Signing agent,
            final List<String> command,
            final String configDirectory,
            final org.fuin.porelo.vault.VaultFile.Opener opener,
            final @Nullable Detached detached,
            final PrintWriter out,
            final String image,
            final Path copies) {
        final org.fuin.porelo.runtime.container.ContainerRuntime podman = context.runtime();
        final String container = org.fuin.porelo.runtime.ContainerName.login();
        final Path named = containerFile(context, agent.name());
        final Path collected = copies.resolve("collected");
        final Path watched = copies.resolve("watch");
        Thread watcher = null;
        final java.util.concurrent.atomic.AtomicBoolean ended =
                new java.util.concurrent.atomic.AtomicBoolean();
        // The finally below covers every ending except the usual one: a login somebody gives up on
        // is a Ctrl-C, and the signal reaches this process before the finally does. Reported as
        // containers left behind after an abandoned login.
        try {
            // Made before the teardown is armed, so a signal finds both to delete.
            Files.createDirectories(collected);
            Files.createDirectories(watched);
        } catch (java.io.IOException ex) {
            return failed(
                    Outcome.FAILED,
                    "the login's temporary directory could not be made: " + ex.getMessage());
        }
        try (Teardown teardown = Teardown.arm(teardown(podman, container, copies))) {
            org.fuin.porelo.wire.Directories.create(named.getParent());
            if (detached == null) {
                // Said beside the lock as the container starts, so a second sign-in names it.
                Files.writeString(named, container);
            }
            // The node's own network, so a login that redirects to a port on localhost reaches
            // something. That is more access than a task ever gets, and it is why this container is
            // removed rather than kept: it exists for the seconds a login takes.
            final List<String> arguments = new ArrayList<>(List.of("run"));
            if (detached != null) {
                arguments.add("--detach");
            } else {
                // Porelo's own way out of a login screen that ignores Ctrl-C: ends 'podman run'
                // and leaves the container running, which is how a detach is told apart below.
                arguments.addAll(List.of("--detach-keys", DETACH_KEYS));
            }
            arguments.addAll(
                    List.of(
                            "--interactive",
                            "--tty",
                            "--network",
                            "host",
                            "--label",
                            AGENT_LABEL + "=" + agent.name(),
                            "--name",
                            container,
                            // The sign-in is written to memory, not to the container's layer.
                            "--mount",
                            inMemory(configDirectory),
                            image));
            arguments.addAll(holding(command, context.limits()));
            if (detached == null) {
                out.println();
                out.println(
                        "What follows is "
                                + agent.name()
                                + "'s own login, not Porelo's - it will"
                                + " ask you things, and Porelo takes over again when it exits.");
                out.println();
                out.println("Two things about doing it in here:");
                out.println();
                out.println(
                        "  * There is no browser in this container. Anything the agent tries to"
                                + " open prints the URL instead, marked with '=== Open this ... ==='."
                                + " Open it on whatever machine you are sitting at.");
                out.println(
                        "  * Nothing is stored unless the login finishes. Ctrl-] ends the"
                                + " login from here, and the container is removed either way.");
                hint(agent.definition().loginFlow(), hostname()).forEach(out::println);
                out.println();
                out.flush();
            }
            // WATCHED WHILE IT RUNS, not collected after it stops. The token is written the moment
            // the login succeeds; everything after that - the agent's own session, how somebody
            // leaves it, whether the terminal is closed on it - is none of this command's business
            // and must not be able to lose it. The operator's point, and it covers a case the exit
            // code never could: an ssh session that dies takes this process with it, and a
            // credential collected only at the end dies with it too.
            final java.util.concurrent.atomic.AtomicReference<Credential> early =
                    new java.util.concurrent.atomic.AtomicReference<>();
            final java.util.concurrent.atomic.AtomicReference<Result> storedEarly =
                    new java.util.concurrent.atomic.AtomicReference<>();
            final Ending ending = new Ending();
            final Path into = watched;
            final java.util.concurrent.atomic.AtomicReference<Integer> exited =
                    new java.util.concurrent.atomic.AtomicReference<>();
            watcher =
                    Thread.ofVirtual()
                            .start(
                                    () ->
                                            watchFor(
                                                    context,
                                                    podman,
                                                    agent,
                                                    container,
                                                    configDirectory,
                                                    into,
                                                    early,
                                                    storedEarly,
                                                    ended,
                                                    ending,
                                                    opener,
                                                    copies.resolve("exit"),
                                                    exited));

            final int ran;
            boolean abandoned = false;
            if (detached == null) {
                ran = context.exec().applyAsInt(podman.host().commandLine(arguments));
            } else {
                final int up = context.exec().applyAsInt(podman.host().commandLine(arguments));
                if (up != 0) {
                    return failed(
                            Outcome.FAILED,
                            "the login container could not be started - podman exited with " + up);
                }
                // Named once it runs, so a second start is given a container it can attach to.
                Files.writeString(named, container);
                detached.started().accept(container);
                abandoned = !waited(context, podman, container, detached.limit());
                ran = 0;
            }
            // A login still running when 'podman run' returned was left with the detach key. Seen
            // and recorded here, before the watch is told to stop: from this moment the watch takes
            // nothing it finds, so a look it began before the detach stores nothing behind it. A
            // watch that took the credential first stopped the container itself, and 'podman run'
            // returned for that.
            // A login that has exited is held for its last look, and a detach key pressed in that
            // moment is a person leaving a finished login: the look below takes what it wrote.
            final @Nullable Integer finished =
                    detached == null
                            ? exitOf(podman, container, copies.resolve("exit-seen"))
                            : null;
            if (finished != null) {
                exited.compareAndSet(null, finished);
            }
            final boolean cancelled =
                    detached == null
                            && finished == null
                            && ending.detach(() -> podman.containers().running(container));

            // Let the watch finish before looking ourselves: a watch still asking the agent for the
            // credential while this asks it too made the second call fail now and then ("Call to
            // ... ExtractCredential failed", the suite, 2026-10-04), and a watch that found it a
            // moment late is a login stored all the same.
            ended.set(true);
            settle(watcher, context.limits());
            // The login's own exit, as the holding process recorded it: 'podman run' ends with
            // the stop that followed.
            final int code = exited.get() != null ? exited.get() : ran;

            // What the agent wrote is not copied out - the person ended the login. The terminal is
            // given back first: a full-screen login page detached from leaves its own screen on,
            // and the line that says it was cancelled was lost in it.
            if (cancelled) {
                podman.containers().remove(container);
                out.print(TERMINAL_RESET);
                out.flush();
                return failed(
                        Outcome.CANCELLED,
                        "the login was ended from this terminal; its container is removed and"
                                + " nothing was stored");
            }

            // LOOK FIRST, then judge the exit code. An agent whose login is "just run me" does not
            // stop when the login is done - it carries on into its own session, and a person who
            // has finished logging in leaves that session however they like. Ctrl-C is a perfectly
            // ordinary way out and gives 130, and treating that as "nothing was stored" threw away
            // a login that had already happened: measured on 2026-09-19 with a real subscription,
            // where the credential sat in the container and Porelo discarded it over an exit code
            // that says nothing about whether the login worked.
            // Copied out rather than read in place: the extractor runs on this machine and knows
            // each agent's own file layout, so the credential is read by the same code 'vault
            // import' uses rather than by something written twice.
            final java.util.Optional<Credential> credential;
            if (early.get() != null) {
                // Ended by the watcher the moment the login wrote it: the container is gone, and
                // what it held is what was found. Whatever the agent's full-screen view left on the
                // terminal goes with it.
                credential = java.util.Optional.of(early.get());
                if (detached == null) {
                    out.print(TERMINAL_RESET);
                    out.flush();
                }
            } else {
                // The watch's last look came before the stop; a container that ended otherwise
                // took its tmpfs with it, and a copy now finds what is still there, or nothing.
                java.util.Optional<Credential> left;
                try {
                    podman.files().copyOut(container, contentsOf(configDirectory), collected);
                    left = agent.extractor().apply(collected);
                } catch (final RuntimeException ex) {
                    left = java.util.Optional.empty();
                }
                credential = left;
            }
            if (credential.isEmpty() && abandoned) {
                return failed(
                        Outcome.NOTHING_TO_COLLECT,
                        "nobody finished the sign-in within "
                                + java.util.Objects.requireNonNull(
                                                detached, "only a detached login is abandoned")
                                        .limit()
                                        .toMinutes()
                                + " minutes; it was stopped and removed");
            }
            if (credential.isEmpty()) {
                // BOTH paths: what the agent declares and where that actually was looked for. "no
                // credential in ~/.agent-a" reads as though this machine's home was searched, and
                // an
                // hour went into asking which of the two it meant.
                final String where =
                        configDirectory
                                + " ("
                                + inContainer(configDirectory)
                                + " in the container)";
                return failed(
                        Outcome.NOTHING_TO_COLLECT,
                        code == 0
                                ? "the login left no credential in "
                                        + where
                                        + " - it may have been cancelled"
                                : "the login exited with "
                                        + code
                                        + " and left no credential in "
                                        + where
                                        + " - it was cancelled or did not finish");
            }
            if (code != 0 && early.get() == null) {
                // Worth saying, and not worth refusing over: the credential is there.
                out.println(
                        "note      the agent exited with "
                                + code
                                + " - its own session,"
                                + " not the login, and the credential was written before that");
            }
            final Result stored = storedEarly.get();
            if (stored != null && stored.outcome() == Outcome.STORED) {
                // In the vault already: asked again, a host vault locked since would say it was
                // not.
                return stored;
            }
            final Credential value;
            try {
                value =
                        ClientPick.pick(
                                credential.get(),
                                tokenHttp(context),
                                java.time.Clock.systemUTC(),
                                context.limits());
            } catch (final ClientPick.NoPair ex) {
                return failed(Outcome.FAILED, "logged in, but " + ex.getMessage());
            }
            return store(context, agent, value, opener);

        } catch (java.io.IOException | RuntimeException ex) {
            return failed(Outcome.FAILED, String.valueOf(ex.getMessage()));
        } finally {
            // The credential was in the copies, and so was every copy the watch made: the agent's
            // whole config directory. Left in /tmp, one directory per login stayed behind with it
            // (found on the test machine, 2026-10-04). The watch is let finish first, so it copies
            // nothing in after.
            ended.set(true);
            if (watcher != null) {
                settle(watcher, context.limits());
            }
            deleteTree(copies);
            try {
                Files.deleteIfExists(named);
            } catch (java.io.IOException ex) {
                // Read only while the lock is held, which ends with this login.
            }
        }
    }

    /**
     * What gives the terminal back after an agent's full-screen login: the main screen, the cursor,
     * plain text, the whole scroll region, line wrapping, no mouse reporting, and a cleared screen.
     */
    static final String TERMINAL_RESET =
            "\033[?1049l\033[?25h\033[0m\033[r\033[?7h\033[?1000l\033[?1002l\033[?1003l\033[?1006l"
                    + "\033[H\033[2J";

    /**
     * What ended a terminal login, decided once between the person's detach and the watch that
     * found the credential: whichever is recorded first, the other gives way.
     */
    static final class Ending {

        private boolean detached;

        private boolean taken;

        /**
         * Records a detach when the container still runs and the watch has not taken the
         * credential.
         *
         * @param running Whether the container still runs, asked under the decision.
         * @return {@code true} when the person detached: nothing the watch finds is taken after.
         */
        synchronized boolean detach(final java.util.function.BooleanSupplier running) {
            if (!taken && running.getAsBoolean()) {
                detached = true;
            }
            return detached;
        }

        /**
         * Runs what the watch does with a credential it found, unless a detach is recorded.
         *
         * @param action Keeps or stores the credential and stops the container.
         */
        synchronized void take(final Runnable action) {
            if (detached) {
                return;
            }
            taken = true;
            action.run();
        }
    }

    /**
     * Returns what a login leaves to clean up, run once on its way out or by a signal's shutdown
     * hook.
     *
     * <p>The copies go with the container: the watch copies the agent's whole config directory, its
     * credential among them, and a {@code SIGHUP} or {@code SIGTERM} never reaches the {@code
     * finally} that deleted them.
     *
     * @param podman The runtime.
     * @param container The login container.
     * @param copies The login's temporary directory.
     * @return The cleanup.
     */
    static Runnable teardown(
            final org.fuin.porelo.runtime.container.ContainerRuntime podman,
            final String container,
            final Path copies) {
        return () -> {
            podman.containers().remove(container);
            deleteTree(copies);
        };
    }

    /** The file in a login's temporary directory whose lock that login holds while it runs. */
    static final String HELD = ".held";

    /**
     * Where a login makes its copies: under {@code $XDG_RUNTIME_DIR}, which is memory, never the
     * system's temporary directory, which may be a disk.
     *
     * @param context The machine.
     * @return The directory, made by the login that needs it.
     */
    static Path copiesBase(final PoreloContext context) {
        return context.paths().xdg().runtime().resolve("login");
    }

    /**
     * Where the login container's holding process says how the login exited: not a secret, so in
     * the container's own layer.
     */
    static final String EXIT_MARKER = "/tmp/porelo-login-exit";

    /**
     * How long a login container holds its memory after the login ended, should nothing collect it:
     * the watch stops it at once, and a watch that failed must not keep it for ever.
     */
    static final java.time.Duration HOLDING = java.time.Duration.ofMinutes(5);

    /**
     * Runs the login and keeps the container, and the tmpfs its sign-in lies in, until it is
     * collected: a tmpfs is gone with its container, so the last look must come before the stop.
     * The login stays the foreground of the terminal; its exit code goes to {@link #EXIT_MARKER}. A
     * stop after the login ended ends the wait at once.
     *
     * @param command The login.
     * @param limits The factors how long it holds follows.
     * @return The container's command.
     */
    static List<String> holding(
            final List<String> command, final org.fuin.porelo.wire.LimitFactors limits) {
        final List<String> wrapped = new ArrayList<>();
        wrapped.add("/bin/sh");
        wrapped.add("-c");
        wrapped.add(
                "\"$@\"; code=$?; printf '%s\\n' \"$code\" > "
                        + EXIT_MARKER
                        + "; trap 'exit 0' TERM; "
                        + ShellSeconds.sleep(limits.machines(HOLDING))
                        + " & wait");
        wrapped.add("porelo-login");
        wrapped.addAll(command);
        return wrapped;
    }

    /**
     * The tmpfs a login's config directory is: owner-only, owned by the agent's user, with what the
     * image put there copied in.
     *
     * @param configDirectory As the agent declares it.
     * @return The {@code --mount} value.
     */
    static String inMemory(final String configDirectory) {
        return "type=tmpfs,destination=" + inContainer(configDirectory) + ",tmpfs-mode=0700,chown";
    }

    /** The prefix of a login's temporary directory. */
    private static final String COPIES = "porelo-login";

    /**
     * The name {@link Files#createTempDirectory} gives a login's temporary directory: the prefix, a
     * dash and digits. The versions before made {@code porelo-login-watch...} and {@code
     * porelo-login...}, without a lock file, and a login of theirs may still run.
     */
    private static final java.util.regex.Pattern COPIES_NAME =
            java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(COPIES) + "-[0-9]+");

    /**
     * How young a login's temporary directory is spared though nobody holds it: one is made a
     * moment before its lock is taken.
     */
    private static final java.time.Duration COPIES_SETTLE = java.time.Duration.ofSeconds(10);

    /**
     * Deletes the temporary directories logins of this account left behind and no running login
     * holds: what a {@code SIGKILL} leaves, which no teardown can cover.
     *
     * <p>Only one made as this version makes it: named so and holding its lock file, whose lock is
     * free. Anything else - an older binary's copies above all, which carry no lock file and may
     * belong to a login still running - is left alone.
     *
     * @param temporary The temporary directory logins make theirs in.
     * @param out Where a deletion is reported.
     */
    static void sweepLeftoverCopies(final Path temporary, final PrintWriter out) {
        final String account = System.getProperty("user.name", "");
        final java.time.Instant settled = java.time.Instant.now().minus(COPIES_SETTLE);
        final List<Path> left = new ArrayList<>();
        try (java.util.stream.Stream<Path> entries = Files.list(temporary)) {
            entries.filter(entry -> COPIES_NAME.matcher(entry.getFileName().toString()).matches())
                    .forEach(
                            entry -> {
                                try {
                                    if (Files.isDirectory(
                                                    entry, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                            && Files.getOwner(
                                                            entry,
                                                            java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                                    .getName()
                                                    .equals(account)
                                            && Files.getLastModifiedTime(
                                                            entry,
                                                            java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                                    .toInstant()
                                                    .isBefore(settled)
                                            && Files.isRegularFile(
                                                    entry.resolve(HELD),
                                                    java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                            && FileLocks.free(entry.resolve(HELD))) {
                                        left.add(entry);
                                    }
                                } catch (java.io.IOException ex) {
                                    // Gone meanwhile, or another's: not this sweep's.
                                }
                            });
        } catch (java.io.IOException | RuntimeException ex) {
            out.println("note      could not check for leftover login copies: " + ex.getMessage());
            return;
        }
        for (final Path entry : left) {
            deleteTree(entry);
            out.println("removed   " + entry + ", left behind by an earlier login");
        }
    }

    /**
     * Waits until a detached login's first process ends, at most for its limit, and stops it then.
     *
     * @param context The machine.
     * @param podman The runtime.
     * @param container The login container.
     * @param limit How long it may run.
     * @return {@code true} when it ended by itself; {@code false} when it was stopped.
     */
    private static boolean waited(
            final PoreloContext context,
            final org.fuin.porelo.runtime.container.ContainerRuntime podman,
            final String container,
            final java.time.Duration limit) {
        final Thread waiting =
                Thread.ofVirtual()
                        .start(
                                () ->
                                        context.exec()
                                                .applyAsInt(
                                                        podman.host()
                                                                .commandLine(
                                                                        List.of(
                                                                                "wait",
                                                                                container))));
        try {
            if (waiting.join(limit)) {
                return true;
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        // A login nobody attached to, or nobody finished, waits on its terminal for ever, holding
        // the agent's lock and a container on the host's network.
        podman.containers().stop(container);
        try {
            if (!waiting.join(context.limits().machines(java.time.Duration.ofSeconds(15)))) {
                waiting.interrupt();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        return false;
    }

    /**
     * Removes login containers whose sign-in no longer runs.
     *
     * <p>Reported from a machine carrying one thirteen hours old: it had outlived an interrupted
     * login from before the teardown existed. Sweeping here rather than only tearing down at the
     * end covers what a teardown structurally cannot - a {@code SIGKILL}, a power cut, or a version
     * that had no teardown at all.
     *
     * <p>A container whose agent's lock is held by another sign-in is that sign-in's, live, and
     * kept: removing it ended a person's login half way. One of this login's own agent is litter,
     * since this login holds that lock; one without an agent label predates the label.
     *
     * @param context The machine.
     * @param agent The agent this login is for, whose lock it holds.
     * @param out Where a removal is reported.
     */
    private static void sweepLeftoverLogins(
            final PoreloContext context, final String agent, final PrintWriter out) {
        final org.fuin.porelo.runtime.container.ContainerRuntime podman = context.runtime();
        try {
            for (final java.util.Map.Entry<String, String> login :
                    podman.containers().loginContainers(AGENT_LABEL).entrySet()) {
                final String owner = login.getValue();
                final boolean leftover =
                        owner.isEmpty()
                                || !ownName(owner)
                                || owner.equals(agent)
                                || FileLocks.free(lockFile(context, owner));
                if (leftover) {
                    podman.containers().remove(login.getKey());
                    out.println(
                            "removed   " + login.getKey() + ", left behind by an earlier login");
                }
            }
        } catch (RuntimeException ex) {
            // A sweep that cannot run is not a reason to refuse a login. The worst case is the
            // container somebody already has staying where it is.
            out.println(
                    "note      could not check for leftover login containers: " + ex.getMessage());
        }
    }

    /**
     * Puts a credential in the vault under the provider its extractor names, or the agent's default
     * where it names none, and closes the question of authorizing it.
     *
     * <p>One method, because it is done from two moments now - the instant the login writes the
     * token, and the ordinary path after the run - and two of these would be two chances to store
     * it under different names.
     *
     * @param context The machine.
     * @param agent Whose credential it is.
     * @param value What was found.
     * @param way How the vault opens.
     * @return {@link Outcome#STORED}, or {@link Outcome#NO_PROVIDER} or {@link
     *     Outcome#VAULT_LOCKED} with nothing stored.
     */
    private static Result store(
            PoreloContext context,
            Signing agent,
            Credential value,
            org.fuin.porelo.vault.VaultFile.Opener way) {
        // Under the provider the sign-in is for: an agent that signs in to several stored a
        // sign-in for one under its default, where a task reaching the other never found it.
        final SelectedProvider.Choice chosen =
                SelectedProvider.consider(
                        context.providers(), agent.definition(), value.provider());
        if (chosen.refusal() != null) {
            return failed(Outcome.NO_PROVIDER, "logged in, but " + chosen.detail());
        }
        final SelectedProvider selection = chosen.selection();
        final String key = selection == null ? agent.name() : selection.name();
        final boolean[] endless = {false};
        try {
            endless[0] =
                    CredentialLifetime.endless(
                            LoginCredentials.keep(
                                    context,
                                    way,
                                    key,
                                    value,
                                    true,
                                    LoginCredentials.kept(selection)),
                            null);
        } catch (final org.fuin.porelo.vault.VaultException ex) {
            // It opened the vault before the login ran; a kept share asked again after 'vault
            // lock' no longer does. Said as what it is, not as a login that failed.
            if (!lockedMeanwhile(context, way)) {
                throw ex;
            }
            return failed(
                    Outcome.VAULT_LOCKED,
                    "logged in, but the vault was locked during the sign-in, so what it made could"
                            + " not be stored - unlock the vault and sign in again");
        }
        // A sign-in is a grant: an interface still showing the question would send the person to
        // authorize what they just did.
        AuthorizationsNeeded.clear(context, key);
        return new Result(
                Outcome.STORED,
                key,
                value.type(),
                value.secret().length(),
                endless[0] ? CredentialLifetime.DETAIL : "");
    }

    /**
     * Watches the login container for the credential and stores it the moment it appears.
     *
     * <p><strong>Why not wait for the process.</strong> An agent whose login is "just run me"
     * writes its token and then carries on into its own session. Waiting for that session to end
     * makes the token's survival depend on how somebody leaves it - and on this process outliving
     * them, which an ssh session closing does not guarantee. Watching makes the token safe the
     * second it exists.
     *
     * <p>It stores with the opener taken before the login started: the terminal belongs to the
     * agent, so nothing could be asked here, and a vault locked meanwhile still takes it.
     *
     * @param context The machine.
     * @param podman Runs the copy.
     * @param agent Whose credential this is.
     * @param container The login container.
     * @param configDirectory What the agent declares.
     * @param into A directory to copy into.
     * @param found Where to put what was found.
     * @param stored Where to put what storing it answered.
     * @param ended Set when the login has ended.
     * @param ending Refuses what is found once the person detached.
     * @param opener What opens the vault.
     */
    private static void watchFor(
            PoreloContext context,
            org.fuin.porelo.runtime.container.ContainerRuntime podman,
            Signing agent,
            String container,
            String configDirectory,
            java.nio.file.Path into,
            java.util.concurrent.atomic.AtomicReference<Credential> found,
            java.util.concurrent.atomic.AtomicReference<Result> stored,
            java.util.concurrent.atomic.AtomicBoolean ended,
            Ending ending,
            org.fuin.porelo.vault.VaultFile.Opener opener,
            java.nio.file.Path marker,
            java.util.concurrent.atomic.AtomicReference<Integer> exited) {
        final java.time.Duration look = context.limits().polling(java.time.Duration.ofSeconds(2));
        while (!ended.get() && !Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(look);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
            if (ended.get()) {
                // Ended while it slept: a look now would store behind a login that was ended.
                return;
            }
            // Asked BEFORE the look: a login that has exited wrote everything it will write, so a
            // look after the mark is the last one, and it is taken while the tmpfs still exists.
            final @Nullable Integer exit = exitOf(podman, container, marker);
            try {
                podman.files().copyOut(container, contentsOf(configDirectory), into);
                final java.util.Optional<Credential> credential = agent.extractor().apply(into);
                if (credential.isEmpty()) {
                    if (exit != null) {
                        lastLook(podman, container, exit, exited);
                        return;
                    }
                    continue;
                }
                // Taken only while no detach is recorded, and in one piece with it: a look begun
                // before the person pressed the detach key and ending after it stores nothing.
                ending.take(
                        () -> {
                            found.set(credential.get());
                            final java.util.Map<String, String> read =
                                    credential.get().attributes();
                            if (read.containsKey(Credential.CLIENT_ID_CANDIDATES)
                                    || read.containsKey(Credential.CLIENT_SECRET_CANDIDATES)) {
                                // Its client is picked once, after the run, by asking the
                                // service; stored here it would be stored before that.
                                podman.containers().stop(container);
                                return;
                            }
                            // Stored here, so that nothing after this moment can lose it; a
                            // refusal is said by the ordinary path after the run.
                            stored.set(store(context, agent, credential.get(), opener));
                            // And then the login is over, said once, by Porelo. Left running, the
                            // agent carried on into its own "Press Enter to continue" while Porelo
                            // said the person could leave it however they liked: two voices for
                            // one moment (2026-10-01). Nothing in the container is needed any
                            // more.
                            podman.containers().stop(container);
                        });
                return;
            } catch (final RuntimeException ex) {
                // The container may not be up yet, or the directory may not exist until the login
                // writes it. Neither is worth reporting: this is a watch, not a check.
                if (exit != null) {
                    lastLook(podman, container, exit, exited);
                    return;
                }
                continue;
            }
        }
    }

    /**
     * Ends a login whose agent exited and left nothing to collect: recorded, then stopped, which
     * ends the {@code podman run} or {@code podman wait} it was held for.
     */
    private static void lastLook(
            final org.fuin.porelo.runtime.container.ContainerRuntime podman,
            final String container,
            final int exit,
            final java.util.concurrent.atomic.AtomicReference<Integer> exited) {
        exited.set(exit);
        podman.containers().stop(container);
    }

    /**
     * Returns how the login exited, once its holding process recorded it.
     *
     * @return The exit code, or {@code null} while the login runs.
     */
    private static @Nullable Integer exitOf(
            final org.fuin.porelo.runtime.container.ContainerRuntime podman,
            final String container,
            final java.nio.file.Path marker) {
        try {
            Files.deleteIfExists(marker);
            podman.files().copyOut(container, EXIT_MARKER, marker);
            return Integer.valueOf(Files.readString(marker).strip());
        } catch (final RuntimeException | java.io.IOException ex) {
            // Not written yet: the login runs.
            return null;
        }
    }

    /**
     * Lets the watch end on its own: it looks at the flag between two looks, never in the middle of
     * asking the agent.
     *
     * <p>Interrupted in the middle, a watch's call to the agent broke off while this asked the
     * agent too, and that call failed now and then ("Call to ... ExtractCredential failed", the
     * suite, 2026-10-04). Interrupted only when it has not ended after a while, so a hung agent
     * cannot keep the login open.
     *
     * @param watcher The watch.
     * @param limits The factors the waits for its end follow.
     */
    private static void settle(
            final Thread watcher, final org.fuin.porelo.wire.LimitFactors limits) {
        try {
            if (!watcher.join(limits.machines(java.time.Duration.ofSeconds(15)))) {
                watcher.interrupt();
                watcher.join(limits.machines(java.time.Duration.ofSeconds(5)));
            }
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Returns a declared config directory as it is inside the container.
     *
     * <p><strong>Not {@code VaultImportCommand.expand}.</strong> That resolves {@code ~} against
     * this machine's home, which is right when reading a directory on the node and wrong here by
     * one user: the agent runs as {@code agent} inside the image, so {@code ~/.agent-a} is {@code
     * /home/agent/.agent-a} there and {@code /home/somebody/.agent-a} on the node. Copying from the
     * second would find nothing and report a login that produced no credential.
     *
     * @param declared The directory as the agent's manifest writes it.
     * @return The absolute path inside the container.
     */
    static String inContainer(String declared) {
        return declared.startsWith("~") ? AGENT_HOME + declared.substring(1) : declared;
    }

    /**
     * Returns what to hand {@code podman cp} so the config directory's CONTENTS are copied.
     *
     * <p><strong>This is why a login has never stored anything.</strong> {@code podman cp
     * container:/home/agent/.agent-a target} copies the directory itself, leaving {@code
     * target/.agent-a/.credentials.json} - while the extractor is handed {@code target} and looks
     * for {@code target/.credentials.json}, one level up from where the file is. So every login
     * found nothing, said "it may have been cancelled", and was believed.
     *
     * <p>The trailing {@code /.} is the difference, measured against podman rather than read: with
     * it, the contents land directly in the target. Nobody had measured a login end to end - It was
     * said of the agent's side, and it was true of Porelo's.
     *
     * @param declared What the agent declares as its config directory.
     * @return The source for a copy, whose contents land in the target.
     */
    static String contentsOf(String declared) {
        return inContainer(declared) + "/.";
    }

    /**
     * Returns image lines installing something for the agent to "open a browser" with.
     *
     * <p><strong>Without this the login stops dead.</strong> An agent asked to authenticate tries
     * to open a browser - through {@code xdg-open}, {@code sensible-browser} or {@code $BROWSER} -
     * and a container has none of them and no display. Measured: the attempt neither succeeds nor
     * reports anything, so the person is left at a prompt that never continues, in a container they
     * did not know how to leave.
     *
     * <p>The shim is not a browser and does not pretend to be one. It prints the URL, loudly, which
     * is exactly what somebody sitting at a different machine needs - and the same trick works for
     * any agent, because all three names are the standard ones.
     *
     * <p>{@code BROWSER} is left unset because it can change the agent's chosen sign-in flow. An
     * agent calling one of the standard browser commands still gets its URL printed.
     *
     * @return Lines to run as root while the login image is built.
     */
    static java.util.List<String> browserShim() {
        final java.util.List<String> script =
                java.util.List.of(
                        "#!/bin/sh",
                        "# Opens nothing. Writes the address where the person can see it, and says which",
                        "# port the login will answer on, so their own machine can forward it.",
                        "url=$1",
                        "rest=${url#*localhost%3A}",
                        "if [ \"$rest\" = \"$url\" ]; then rest=${url#*localhost:}; fi",
                        "if [ \"$rest\" = \"$url\" ]; then port=; else port=${rest%%[!0-9]*}; fi",
                        "printf \"\\n=== Open this in a browser on your own machine: ===\\n\"",
                        "# OSC 8, so a terminal that renders hyperlinks offers it with a press. The plain",
                        "# text is printed too, for a terminal that does not.",
                        "# BEL rather than ESC-backslash to close them: both are valid, the first needs",
                        "# no backslash at all, and a backslash through a shell inside a RUN line inside",
                        "# a Java string is where this went wrong the first time - it printed a literal",
                        "# n where a newline belonged.",
                        "# id=porelo-login marks it as OURS. A program may print links of its own - an",
                        "# agent that also offers a code flow prints one - and a client that cannot tell",
                        "# them apart can only guess which to put first. The mark says this is the page",
                        "# the login is waiting on, the same way the forward marker says the port.",
                        "printf \"\\033]8;id=porelo-login;%s\\007%s\\033]8;;\\007\\n\" \"$url\" \"$url\"",
                        "# And the port, said rather than left to be read out of the query string.",
                        "if [ -n \"$port\" ]; then printf \"\\033]5379;forward;%s\\007\" \"$port\"; fi",
                        "if [ -n \"$port\" ]; then",
                        "  printf \"    it will answer on localhost:%s of the machine\\n\\n\" \"$port\"",
                        "fi");
        final String encoded =
                java.util.Base64.getEncoder()
                        .encodeToString(
                                String.join("\n", script)
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        final java.util.List<String> lines = new java.util.ArrayList<>();
        lines.add("# There is no browser in here and no display. Anything trying to open one gets");
        lines.add("# this instead. It is written base64 because the quoting of the escape");
        lines.add("# sequences through a RUN line is unreadable either way, and a blob with the");
        lines.add("# script printed above it is honest about what it is. Line by line:");
        for (final String line : script) {
            lines.add("#   " + line);
        }
        lines.add("RUN echo " + encoded + " | base64 -d > /usr/local/bin/xdg-open \\");
        lines.add("    && chmod 0755 /usr/local/bin/xdg-open \\");
        lines.add("    && ln -sf /usr/local/bin/xdg-open /usr/local/bin/sensible-browser \\");
        lines.add("    && ln -sf /usr/local/bin/xdg-open /usr/local/bin/www-browser");
        return java.util.List.copyOf(lines);
    }

    /**
     * Returns this machine's name, for the forward somebody may have to set up.
     *
     * <p>Printed rather than left as {@code <this machine>}: whoever needs the command is already
     * doing something fiddly, and a line they can edit beats one they have to compose.
     *
     * @return The host name, or a placeholder when it cannot be read.
     */
    private static String hostname() {
        try {
            return java.net.InetAddress.getLocalHost().getHostName();
        } catch (java.net.UnknownHostException ex) {
            return "<this machine>";
        }
    }

    private static void deleteTree(Path directory) {
        try (var walk = Files.walk(directory)) {
            walk.sorted(java.util.Comparator.reverseOrder())
                    .forEach(
                            path -> {
                                try {
                                    Files.deleteIfExists(path);
                                } catch (java.io.IOException ignored) {
                                    // Best effort: what matters is that the vault has it, and a
                                    // temporary directory that outlives this is a smaller problem
                                    // than failing here.
                                }
                            });
        } catch (java.io.IOException ignored) {
            // Same.
        }
    }
}
