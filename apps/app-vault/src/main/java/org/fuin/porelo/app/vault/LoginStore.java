package org.fuin.porelo.app.vault;

import static org.fuin.porelo.app.vault.AgentLogin.failed;
import static org.fuin.porelo.app.vault.AgentLogin.lockedMeanwhile;
import static org.fuin.porelo.app.vault.LoginRun.EXIT_MARKER;
import static org.fuin.porelo.app.vault.LoginRun.TERMINAL_RESET;
import static org.fuin.porelo.app.vault.LoginRun.contentsOf;
import static org.fuin.porelo.app.vault.LoginRun.inContainer;
import static org.fuin.porelo.app.vault.LoginSweeps.deleteTree;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.agent.api.Credential;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.app.model.CredentialLifetime;
import org.fuin.porelo.app.model.LoginCredentials;
import org.fuin.porelo.app.vault.AgentLogin.Detached;
import org.fuin.porelo.app.vault.AgentLogin.Outcome;
import org.fuin.porelo.app.vault.AgentLogin.Result;
import org.fuin.porelo.app.vault.AgentLogin.Signing;
import org.fuin.porelo.runtime.CopyRefused;
import org.fuin.porelo.vault.oauth.TokenPurchase;
import org.jspecify.annotations.Nullable;

/** Collects a login's credential in memory and stores it with the opener taken before the login. */
final class LoginStore {

    private final PoreloContext context;

    private final AgentLogin.Parts parts;

    /**
     * Constructor with what a sign-in is made of.
     *
     * @param context The machine.
     * @param parts The sign-in's parts.
     */
    LoginStore(final PoreloContext context, final AgentLogin.Parts parts) {
        this.context = java.util.Objects.requireNonNull(context, "context");
        this.parts = java.util.Objects.requireNonNull(parts, "parts");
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
    static @Nullable String standInTokenUrl(final String url) {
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
     * @param tokens How the token endpoint is asked, where a client secret is to be picked.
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
            final AgentLogin.TokenAsking tokens) {
        return keepFrom(
                context,
                way,
                key,
                found,
                tokenUrl,
                kept,
                directory,
                tokens,
                org.fuin.porelo.wire.LimitFactors.DEFAULT);
    }

    /**
     * Keeps a sign-in as {@link #keepFrom(PoreloContext, org.fuin.porelo.vault.VaultFile.Opener,
     * String, java.util.Optional, String, java.util.Set, Path, AgentLogin.TokenAsking)} does,
     * picking its client within the time limits the account's factors make.
     *
     * @param context The machine.
     * @param way How the vault is opened.
     * @param key The provider's name.
     * @param found What the agent left.
     * @param tokenUrl A stand-in's token endpoint replacing the agent's, or {@code null}.
     * @param kept The attributes the provider sends beside the token.
     * @param directory Where it was read, for the refusal.
     * @param tokens How the token endpoint is asked.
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
            final AgentLogin.TokenAsking tokens,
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
            value = tokens.pick(pointed, java.time.Clock.systemUTC(), limits);
        } catch (final ClientPick.NoPair ex) {
            return failed(Outcome.FAILED, ex.getMessage() + " - nothing was kept");
        }
        final Credential renewed;
        try {
            renewed = renewedIfEnded(context, key, value, tokens, limits);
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
            final AgentLogin.TokenAsking tokens,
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
                || !org.fuin.porelo.vault.oauth.Grants.secure(url)) {
            return value;
        }
        final String[] rotated = {refresh};
        final TokenPurchase purchase =
                tokens.purchase(
                                new TokenPurchase.Refresh(
                                        url,
                                        client,
                                        value.attributes().get(Credential.CLIENT_SECRET),
                                        refresh,
                                        next -> rotated[0] = next),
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
     * @param agentName Which agent, or {@code null} for the only one installed.
     * @param directory Where the sign-in's files are.
     * @param tokenUrl A stand-in's token endpoint replacing the agent's, or {@code null}.
     * @return What happened.
     */
    Result fromDirectory(
            final @Nullable String agentName,
            final Path directory,
            final @Nullable String tokenUrl) {
        try (AgentLogin.Agents agents = parts.agents().get()) {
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
            final Signing agent = found.get();
            final String own = ownSignIn(agent, directory);
            if (own != null) {
                return failed(Outcome.SIGN_IN_INSTEAD, own);
            }
            final SelectedProvider selection =
                    SelectedProvider.choose(context.providers(), agent.definition(), null);
            final String key = selection == null ? agent.name() : selection.name();
            final java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> way =
                    parts.opening().opener();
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
                    agent.extractor().apply(directory),
                    tokenUrl,
                    LoginCredentials.kept(selection),
                    directory,
                    parts.tokens().apply(key),
                    context.limits());
        } catch (RuntimeException ex) {
            return failed(Outcome.FAILED, String.valueOf(ex.getMessage()));
        }
    }

    /** Why the sign-in in the agent's own directory is not kept, or {@code null} to keep it. */
    private @Nullable String ownSignIn(final Signing agent, final Path directory) {
        final String declared = agent.definition().configDirectory();
        if (declared == null || !same(directory, inHome(declared))) {
            return null;
        }
        final Credential held = agent.extractor().apply(directory).orElse(null);
        if (held == null
                || org.fuin.porelo.app.model.ProviderCredentials.API_KEY.equals(held.type())) {
            return null;
        }
        final SelectedProvider selection =
                SelectedProvider.consider(context.providers(), agent.definition(), held.provider())
                        .selection();
        return CredentialImport.signInInstead(
                agent.name(),
                ProviderSignIn.of(
                        context,
                        selection == null ? null : selection.definition(),
                        agent.definition()));
    }

    private Path inHome(final String declared) {
        return declared.startsWith("~")
                ? VaultImportCommand.expand(declared, context.paths().xdg().home())
                : Path.of(declared);
    }

    /** Whether two paths are one directory, links followed; one that is not there is no other. */
    private static boolean same(final Path one, final Path other) {
        if (!Files.exists(one) || !Files.exists(other)) {
            return false;
        }
        try {
            return Files.isSameFile(one, other);
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /**
     * What ended a terminal login, decided once between the person's detach and the watch that
     * found the credential: whichever is recorded first, the other gives way.
     */
    static final class Ending {

        /** What ended a terminal login, as {@link #detach} decided it. */
        enum Left {

            /** The login ended by itself, or the watch took its credential first. */
            STAYED,

            /** The person detached from a login that still ran. */
            LEFT,

            /**
             * The runtime could not say whether the login still ran: taken as a detach, so nothing
             * is stored, but said as a failed sign-in.
             */
            UNASKED
        }

        private boolean detached;

        private boolean taken;

        /**
         * Records a detach when the container still runs, or the runtime cannot say, and the watch
         * has not taken the credential.
         *
         * @param running Whether the container still runs, asked under the decision.
         * @return What ended it: after {@link Left#LEFT} or {@link Left#UNASKED} nothing the watch
         *     finds is taken.
         */
        synchronized Left detach(
                final java.util.function.Supplier<org.fuin.porelo.runtime.container.RunAnswer>
                        running) {
            if (taken) {
                return Left.STAYED;
            }
            if (detached) {
                return Left.LEFT;
            }
            return switch (running.get()) {
                case RUNS -> {
                    detached = true;
                    yield Left.LEFT;
                }
                case UNANSWERED -> {
                    detached = true;
                    yield Left.UNASKED;
                }
                case ENDED -> Left.STAYED;
            };
        }

        /** Lets the watch take nothing from now on; what it took before stays taken. */
        synchronized void close() {
            detached = true;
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

    /**
     * Puts a credential in the vault under the provider its extractor names, or the agent's default
     * where it names none, and closes the question of authorizing it.
     *
     * <p>One method, because it is done from two moments now - the instant the login writes the
     * token, and the ordinary path after the run - and two of these would be two chances to store
     * it under different names.
     *
     * @param agent Whose credential it is.
     * @param value What was found.
     * @param way How the vault opens.
     * @return {@link Outcome#STORED}, or {@link Outcome#NO_PROVIDER} or {@link
     *     Outcome#VAULT_LOCKED} with nothing stored.
     */
    Result store(Signing agent, Credential value, org.fuin.porelo.vault.VaultFile.Opener way) {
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
            if (!lockedMeanwhile(parts.vault(), way)) {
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
     * @param podman Runs the copy.
     * @param agent Whose credential this is.
     * @param container The login container.
     * @param configDirectory What the agent declares.
     * @param into A directory each look has a folder of its own in, while it lasts.
     * @param found Where to put what was found.
     * @param stored Where to put what storing it answered, or why it can never be collected.
     * @param ended Set when the login has ended.
     * @param ending Refuses what is found once the person detached.
     * @param opener What opens the vault.
     */
    void watchFor(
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
            @Nullable Integer exit = null;
            try {
                exit = exitOf(podman, container, marker);
                final java.util.Optional<Credential> credential =
                        look(podman, agent, container, configDirectory, into);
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
                            stored.set(store(agent, credential.get(), opener));
                            // And then the login is over, said once, by Porelo. Left running, the
                            // agent carried on into its own "Press Enter to continue" while Porelo
                            // said the person could leave it however they liked: two voices for
                            // one moment (2026-10-01). Nothing in the container is needed any
                            // more.
                            podman.containers().stop(container);
                        });
                return;
            } catch (final CopyRefused ex) {
                // No later look changes it. Said by the path after the run, unless the person left.
                ending.take(
                        () -> {
                            stored.set(notCollected(ex));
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
     * Looks once for the credential, in a new and empty folder that is removed again: what one look
     * brings neither adds to the next one's nor stands in its way.
     */
    private static java.util.Optional<Credential> look(
            final org.fuin.porelo.runtime.container.ContainerRuntime podman,
            final Signing agent,
            final String container,
            final String configDirectory,
            final Path base) {
        final Path folder = base.resolve("look");
        try {
            // There only where an earlier removal failed: then nothing more is copied beside it.
            LoginSweeps.removeCopy(folder);
            Files.createDirectory(folder);
            final Path copied = Files.createDirectory(folder.resolve("copied"));
            podman.files().copyOut(container, contentsOf(configDirectory), copied);
            return agent.extractor().apply(copied);
        } catch (final java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        } finally {
            try {
                LoginSweeps.removeCopy(folder);
            } catch (final java.io.IOException ex) {
                // A credential that was found is not lost over it: the next look begins with the
                // same removal and copies nothing until it succeeds.
            }
        }
    }

    /** What is said of a sign-in that can never be copied out of its container. */
    private static Result notCollected(final CopyRefused why) {
        return failed(
                Outcome.FAILED,
                "the sign-in could not be collected, and nothing was stored: " + why.getMessage());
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
     * @throws CopyRefused When it can never be read.
     */
    static @Nullable Integer exitOf(
            final org.fuin.porelo.runtime.container.ContainerRuntime podman,
            final String container,
            final java.nio.file.Path marker) {
        try {
            Files.deleteIfExists(marker);
            podman.files().copyOut(container, EXIT_MARKER, marker);
            return Integer.valueOf(Files.readString(marker).strip());
        } catch (final CopyRefused ex) {
            throw ex;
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
    static void settle(final Thread watcher, final org.fuin.porelo.wire.LimitFactors limits) {
        try {
            if (!watcher.join(limits.machines(java.time.Duration.ofSeconds(15)))) {
                watcher.interrupt();
                watcher.join(limits.machines(java.time.Duration.ofSeconds(5)));
            }
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /** Collects after the watch has settled and cancellation has been judged, then stores once. */
    Result collected(
            final org.fuin.porelo.runtime.container.ContainerRuntime podman,
            final Signing agent,
            final String container,
            final String configDirectory,
            final org.fuin.porelo.vault.VaultFile.Opener opener,
            final @Nullable Detached detached,
            final PrintWriter out,
            final Path collected,
            final java.util.concurrent.atomic.AtomicReference<Credential> early,
            final java.util.concurrent.atomic.AtomicReference<Result> storedEarly,
            final int code,
            final LoginSweeps.Waited waited) {
        // LOOK FIRST, then judge the exit code. An agent whose login is "just run me" does not
        // stop when the login is done - it carries on into its own session, and a person who
        // has finished logging in leaves that session however they like. Ctrl-C is a perfectly
        // ordinary way out and gives 130, and treating that as "nothing was stored" threw away
        // a login that had already happened: measured on 2026-09-19 with a real subscription,
        // where the credential sat in the container and Porelo discarded it over an exit code
        // that says nothing about whether the login worked.
        final Result refused = storedEarly.get();
        if (early.get() == null && refused != null) {
            // The watch found that nothing can ever be copied out, and stopped the login.
            if (detached == null) {
                out.print(TERMINAL_RESET);
                out.flush();
            }
            return refused;
        }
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
                left = look(podman, agent, container, configDirectory, collected);
            } catch (final CopyRefused ex) {
                return notCollected(ex);
            } catch (final RuntimeException ex) {
                left = java.util.Optional.empty();
            }
            credential = left;
        }
        if (credential.isEmpty() && waited == LoginSweeps.Waited.CLOSED) {
            return failed(
                    Outcome.CANCELLED,
                    "the login's terminal was closed before the login had finished; its container"
                            + " is removed and nothing was stored");
        }
        if (credential.isEmpty() && waited == LoginSweeps.Waited.LIMIT) {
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
                    configDirectory + " (" + inContainer(configDirectory) + " in the container)";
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
                    parts.tokens()
                            .apply(providerOf(agent, credential.get()))
                            .pick(credential.get(), java.time.Clock.systemUTC(), context.limits());
        } catch (final ClientPick.NoPair ex) {
            return failed(Outcome.FAILED, "logged in, but " + ex.getMessage());
        }
        return store(agent, value, opener);
    }

    /** The provider a sign-in is for, else the agent's own name, as {@link #store} keeps it. */
    private String providerOf(final Signing agent, final Credential value) {
        final SelectedProvider selection =
                SelectedProvider.consider(context.providers(), agent.definition(), value.provider())
                        .selection();
        return selection == null ? agent.name() : selection.name();
    }
}
