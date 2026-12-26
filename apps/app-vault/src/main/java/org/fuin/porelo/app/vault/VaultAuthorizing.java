package org.fuin.porelo.app.vault;

import java.time.Instant;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.CredentialLifetime;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.core.process.PersonWait;
import org.fuin.porelo.core.process.StepLog;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.vault.oauth.CodeGrant;
import org.fuin.porelo.vault.oauth.DeviceGrant;
import org.fuin.porelo.vault.oauth.TokenPurchase;
import org.jspecify.annotations.Nullable;

/** Selects authorization flows and keeps grants independently of the calling interface. */
public final class VaultAuthorizing {

    private final VaultFile vault;
    private final Supplier<VaultFile.Opener> opener;
    private final Consumer<String> clear;
    private final @Nullable PoreloContext context;

    /**
     * Constructor.
     *
     * @param vault The account's vault.
     * @param opener Whatever opens it, asked only when a grant can be kept.
     * @param clear Clears the answered authorization question after storage succeeds.
     */
    public VaultAuthorizing(
            final VaultFile vault,
            final Supplier<VaultFile.Opener> opener,
            final Consumer<String> clear) {
        this(vault, opener, clear, null);
    }

    private VaultAuthorizing(
            final VaultFile vault,
            final Supplier<VaultFile.Opener> opener,
            final Consumer<String> clear,
            final @Nullable PoreloContext context) {
        this.vault = vault;
        this.opener = opener;
        this.clear = clear;
        this.context = context;
    }

    /**
     * Returns the service for an account: its vault, whatever opens it without asking first, and
     * the authorization questions a kept grant answers.
     *
     * @param context Where the vault is.
     * @return The service.
     */
    public static VaultAuthorizing of(final PoreloContext context) {
        return new VaultAuthorizing(
                context.vault(),
                context::requireOpener,
                name -> AuthorizationsNeeded.clear(context, name),
                context);
    }

    /**
     * Stores a provider's chosen authorization configuration with the opener already obtained; no
     * authorization question is answered by it.
     */
    public static void declare(
            final PoreloContext context,
            final VaultFile.Opener opener,
            final String name,
            final VaultEntry entry) {
        new VaultAuthorizing(context.vault(), () -> opener, credential -> {}).declare(name, entry);
    }

    /** Stores the chosen configuration without replacing a sign-in's companion entries. */
    public void declare(final String name, final VaultEntry entry) {
        vault.update(
                opener.get(),
                entries -> {
                    entries.put(name, entry);
                    return entries;
                });
    }

    /**
     * What a person is shown: a link, and where a flow needs them, a code to type or a port to
     * forward.
     *
     * @param link The link, whole.
     * @param code The code to type if the link does not carry it, or empty.
     * @param port The loopback port the answer comes back to, or 0.
     * @param expiresIn How long the decision is waited for.
     */
    public record Shown(String link, String code, int port, java.time.Duration expiresIn) {

        /**
         * Returns the code to type.
         *
         * @return The code.
         */
        public String userCode() {
            return code;
        }
    }

    /** One way a person grants an authorization: shown something, then decided. */
    public interface Flow {

        /**
         * Starts: what the person is to be shown.
         *
         * @return What to show.
         * @throws TokenPurchase.Refused If the service refuses or cannot be reached, or the answer
         *     has nowhere to land.
         */
        Shown start() throws TokenPurchase.Refused;

        /**
         * Shows the person what the flow started with and waits until they decided or the time ran
         * out, as one wait of the step log.
         *
         * @param <E> What showing it can end in.
         * @param showing Shows it.
         * @return What was decided.
         * @throws TokenPurchase.Refused If the service answers something the flow does not know, or
         *     cannot be reached.
         * @throws InterruptedException If interrupted while waiting.
         * @throws E If it cannot be shown; nothing is waited for then.
         */
        <E extends Exception> DeviceGrant.Outcome await(Showing<E> showing)
                throws TokenPurchase.Refused, InterruptedException, E;
    }

    /**
     * Shows a person what a flow started with.
     *
     * @param <E> What it can end in.
     */
    @FunctionalInterface
    public interface Showing<E extends Exception> {

        /**
         * Shows it.
         *
         * @throws E If it cannot be shown.
         */
        void show() throws E;
    }

    /** A service's own wait for the person's decision. */
    @FunctionalInterface
    interface Deciding {

        /** Waits, and answers what was decided. */
        DeviceGrant.Outcome await() throws TokenPurchase.Refused, InterruptedException;
    }

    /**
     * Shows and waits, with a line of the step log before it is shown and one once it is decided.
     *
     * @param expiresIn How long the decision is waited for; without any time nobody is waited for.
     * @param showing Shows it.
     * @param deciding Waits.
     * @return What was decided.
     */
    static <E extends Exception> DeviceGrant.Outcome decided(
            final java.time.Duration expiresIn, final Showing<E> showing, final Deciding deciding)
            throws TokenPurchase.Refused, InterruptedException, E {
        if (!expiresIn.isPositive()) {
            showing.show();
            return deciding.await();
        }
        try (PersonWait wait = PersonWait.begun(StepLog.Name.WAIT_SIGN_IN)) {
            try {
                showing.show();
            } catch (final Throwable ex) {
                if (ex instanceof java.io.IOException) {
                    // Whoever asked is gone, and nobody else was told where to decide.
                    wait.unanswered();
                } else {
                    wait.failed();
                }
                throw ex;
            }
            final DeviceGrant.Outcome outcome;
            try {
                outcome = deciding.await();
            } catch (final InterruptedException ex) {
                wait.unanswered();
                throw ex;
            }
            if ("expired".equals(outcome.state())) {
                wait.unanswered();
            } else {
                wait.answered();
            }
            return outcome;
        }
    }

    /**
     * Returns how a service is reached for a grant: the account's trusted certificates, and no
     * redirect followed, since a redirect would carry the request to a host nobody named.
     *
     * @param context Where the account's certificates are.
     * @return The client.
     */
    public static org.fuin.porelo.forge.http.Http http(PoreloContext context) {
        return org.fuin.porelo.core.net.TrustedCertificates.http(
                org.fuin.porelo.core.net.TrustedCertificates.file(context.paths().xdg()),
                connect(context.limits()),
                org.fuin.porelo.core.process.RunningTelemetry.observer());
    }

    /**
     * Returns how long a service has to take the connection.
     *
     * @param limits The factors.
     * @return Thirty seconds under {@code services}.
     */
    public static java.time.Duration connect(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.services(java.time.Duration.ofSeconds(30));
    }

    /**
     * How long a person has to answer a redirect, where no service says; a person's own time, so it
     * follows no factor.
     */
    static final java.time.Duration REDIRECT_WAIT = java.time.Duration.ofMinutes(10);

    /**
     * Returns the flow for a vault entry that names a service: the device code where the entry is
     * of that kind, the redirect otherwise.
     *
     * <p>An entry that names only the service is completed first, from the service's metadata and
     * with a client registered there where it has no client id; an entry completed before is used
     * as it is.
     *
     * @param context Where the vault is.
     * @param name The entry.
     * @return The flow.
     * @throws IllegalArgumentException If the entry is not of a kind a person grants, or lacks a
     *     setting, or its name is a provider's whose file is refused.
     * @throws TokenPurchase.Refused If an entry naming only its service cannot be completed.
     */
    public static Flow flowFor(PoreloContext context, String name) throws TokenPurchase.Refused {
        final String refusal = context.declaredProviders().refusal(name);
        if (refusal != null) {
            throw new IllegalArgumentException(refusal);
        }
        final org.fuin.porelo.vault.oauth.OAuthHttp http =
                org.fuin.porelo.app.model.EntryService.reached(context, name, http(context));
        ServiceRegistration.complete(context, name, http);
        final VaultEntry entry = context.credentials().get(name);
        if (entry != null && DeviceGrant.KIND.equals(entry.type())) {
            return device(context, DeviceGrant.Client.of(entry.value(), entry.settings()), http);
        }
        if (entry != null && CodeGrant.KIND.equals(entry.type())) {
            return browser(context, CodeGrant.Client.of(entry.value(), entry.settings()), http);
        }
        throw new IllegalArgumentException(
                "'"
                        + name
                        + "' is not a vault entry of kind "
                        + DeviceGrant.KIND
                        + " or "
                        + CodeGrant.KIND
                        + "; store one with 'porelo vault put "
                        + name
                        + " --type "
                        + DeviceGrant.KIND
                        + " --setting client_id=... --setting device_authorization_url=..."
                        + " --setting token_url=... --setting scopes=...', or with --type "
                        + CodeGrant.KIND
                        + " and --setting authorization_url=... in place of the device URL");
    }

    /**
     * Returns the device code flow for a client, however it was made known.
     *
     * @param context Where the account's limits are.
     * @param client The client.
     * @param http How the service is reached.
     * @return The flow.
     */
    static Flow device(
            final PoreloContext context,
            final DeviceGrant.Client client,
            final org.fuin.porelo.vault.oauth.OAuthHttp http) {
        final DeviceGrant grant = new DeviceGrant(client, http).limitedBy(context.limits());
        return new Flow() {

            private DeviceGrant.@org.jspecify.annotations.Nullable Started started;

            @Override
            public Shown start() throws TokenPurchase.Refused {
                final DeviceGrant.Started now = grant.start();
                started = now;
                return new Shown(now.link(), now.userCode(), 0, now.expiresIn());
            }

            @Override
            public <E extends Exception> DeviceGrant.Outcome await(final Showing<E> showing)
                    throws TokenPurchase.Refused, InterruptedException, E {
                final DeviceGrant.Started now = java.util.Objects.requireNonNull(started);
                return decided(
                        now.expiresIn(),
                        showing,
                        () -> grant.await(now, duration -> Thread.sleep(duration)));
            }
        };
    }

    /**
     * Returns the redirect flow for a client, however it was made known.
     *
     * @param context Where the account's limits are.
     * @param client The client.
     * @param http How the service is reached.
     * @return The flow.
     */
    static Flow browser(
            final PoreloContext context,
            final CodeGrant.Client client,
            final org.fuin.porelo.vault.oauth.OAuthHttp http) {
        final CodeGrant grant = new CodeGrant(client, http).limitedBy(context.limits());
        return new Flow() {

            private CodeGrant.@org.jspecify.annotations.Nullable Started started;

            @Override
            public Shown start() throws TokenPurchase.Refused {
                final CodeGrant.Started now = grant.start(REDIRECT_WAIT);
                started = now;
                return new Shown(now.link(), "", now.port(), now.expiresIn());
            }

            @Override
            public <E extends Exception> DeviceGrant.Outcome await(final Showing<E> showing)
                    throws TokenPurchase.Refused, InterruptedException, E {
                final CodeGrant.Started now = java.util.Objects.requireNonNull(started);
                return decided(now.expiresIn(), showing, () -> grant.await(now));
            }
        };
    }

    /**
     * Says what the person is to do: the link, the code where there is one, the port to forward
     * where the answer comes back to this machine, and how long the decision is waited for.
     *
     * @param started What the flow started with.
     * @param out Where it is said.
     */
    static void show(final Shown started, final java.io.PrintWriter out) {
        out.println("open      " + started.link());
        if (!started.code().isEmpty()) {
            out.println("code      " + started.userCode());
        }
        if (started.port() > 0) {
            // The answer comes back to this machine's loopback; from elsewhere, the port has to
            // follow.
            out.println(
                    "from elsewhere, forward the answer's port first:  ssh -L "
                            + started.port()
                            + ":127.0.0.1:"
                            + started.port()
                            + " <this machine>");
        }
        out.println(
                "waiting   up to " + started.expiresIn().toMinutes() + " minutes for a decision");
        out.flush();
    }

    /**
     * Whether a grant was kept, and what to tell the person about it.
     *
     * @param kept Whether it is in the vault now.
     * @param detail Why not, or what to know about what was kept; "" for nothing.
     */
    public record Kept(boolean kept, String detail) {}

    /**
     * Keeps a grant using the configured vault and authorization questions.
     *
     * @param name The credential.
     * @param outcome What the service granted.
     * @return Whether it was kept and what to tell the person.
     */
    public Kept keepGranted(final String name, final DeviceGrant.Outcome outcome) {
        final org.fuin.porelo.agent.api.ProviderDirectory.Found declared =
                context == null ? null : context.declaredProviders();
        final String refusal = declared == null ? null : declared.refusal(name);
        if (refusal != null) {
            return new Kept(false, refusal + "; the grant was not kept");
        }
        final org.fuin.porelo.agent.api.ProviderDefinition provider =
                declared == null ? null : declared.providers().get(name);
        if (provider != null) {
            return keepForProvider(provider, name, outcome);
        }
        if (outcome.refreshToken() == null
                && outcome.expiresIn() == null
                && outcome.accessToken() != null) {
            keep(name, outcome.accessToken(), CredentialLifetime.HELD);
            return new Kept(
                    true,
                    "the service gave a token that does not expire, which removing it here cannot"
                            + " revoke");
        }
        if (outcome.refreshToken() == null) {
            return new Kept(
                    false,
                    "the service granted no refresh token, so the grant would end within the hour;"
                            + " ask for a scope that permits one - often 'offline_access' - and"
                            + " authorize again");
        }
        keep(name, outcome.refreshToken());
        return new Kept(true, "");
    }

    /**
     * Keeps what a provider was granted as the provider's record: a token that never ends as an
     * {@code access-token}, a renewable grant as an {@code oauth} sign-in whose renewal client is
     * the one the grant was made to.
     */
    private Kept keepForProvider(
            final org.fuin.porelo.agent.api.ProviderDefinition provider,
            final String name,
            final DeviceGrant.Outcome outcome) {
        final PoreloContext machine = java.util.Objects.requireNonNull(context);
        final String token = outcome.accessToken();
        if (token == null || token.isBlank()) {
            return new Kept(false, "the service gave no access token, so nothing was kept");
        }
        final ProviderCredentials.Signed signed;
        final String detail;
        if (outcome.refreshToken() == null && outcome.expiresIn() == null) {
            signed =
                    ProviderCredentials.Signed.of(
                            ProviderCredentials.ACCESS_TOKEN, token, null, null, Map.of(), null);
            detail =
                    "the service gave a token that does not expire, which removing it here cannot"
                            + " revoke";
        } else if (outcome.refreshToken() == null) {
            return new Kept(
                    false,
                    "the service granted no refresh token, so the grant would end within the hour;"
                            + " ask for a scope that permits one - often 'offline_access' - and"
                            + " authorize again");
        } else {
            final VaultEntry client = machine.credentials().get(name);
            if (client == null) {
                return new Kept(false, "the vault holds no client for '" + name + "'");
            }
            final org.fuin.porelo.vault.oauth.Grants.Service service =
                    org.fuin.porelo.vault.oauth.Grants.service(
                            client.type(), client.value(), client.settings());
            signed =
                    ProviderCredentials.Signed.of(
                            ProviderCredentials.OAUTH,
                            token,
                            outcome.refreshToken(),
                            service.clientSecret(),
                            Map.of(
                                    ProviderCredentials.TOKEN_URL,
                                    service.tokenUrl(),
                                    ProviderCredentials.CLIENT_ID,
                                    service.clientId()),
                            outcome.expiresIn() == null
                                    ? null
                                    : Instant.now().plus(outcome.expiresIn()));
            detail = "";
        }
        try {
            new ProviderCredentials(machine).store(provider, signed, opener.get());
        } catch (java.io.IOException ex) {
            throw new org.fuin.porelo.vault.VaultException(
                    "cannot keep the grant: " + ex.getMessage());
        }
        // The question is answered: an interface showing it sees "granted" next.
        clear.accept(name);
        return new Kept(true, detail);
    }

    /**
     * Keeps a refresh token.
     *
     * @param name The credential.
     * @param token The refresh token, never described in a message.
     */
    public void keep(final String name, final String token) {
        keep(name, token, "refresh-token");
    }

    private void keep(final String name, final String token, final String type) {
        final VaultEntry kept =
                new VaultEntry(
                        token,
                        type,
                        Map.of(
                                "granted_by",
                                System.getProperty("user.name", "unknown"),
                                "granted_at",
                                Instant.now().toString()));
        // Whatever opens it without asking first - the daemon's way in is often a device's share -
        // then the prompt.
        final org.fuin.porelo.vault.VaultFile.Opener opener = this.opener.get();
        vault.update(
                opener,
                entries -> {
                    entries.put(TaskSecrets.GRANT_PREFIX + name, kept);
                    return entries;
                });
        // The question is answered: an interface showing it sees "granted" next.
        clear.accept(name);
    }
}
