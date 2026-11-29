package org.fuin.porelo.app;

import java.time.Instant;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.fuin.porelo.supervisor.CodeGrant;
import org.fuin.porelo.supervisor.DeviceGrant;
import org.fuin.porelo.supervisor.TokenPurchase;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;

/** Selects authorization flows and keeps grants independently of the calling interface. */
public final class VaultAuthorizing {

    private final VaultFile vault;
    private final Supplier<VaultFile.Opener> opener;
    private final Consumer<String> clear;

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
        this.vault = vault;
        this.opener = opener;
        this.clear = clear;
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
                name -> AuthorizationsNeeded.clear(context, name));
    }

    /**
     * Stores a provider's chosen authorization configuration with the opener already obtained; no
     * authorization question is answered by it.
     */
    static void declare(
            final PoreloContext context,
            final VaultFile.Opener opener,
            final String name,
            final VaultEntry entry) {
        new VaultAuthorizing(context.vault(), () -> opener, credential -> {}).declare(name, entry);
    }

    /** Stores the chosen configuration without replacing a sign-in's companion entries. */
    void declare(final String name, final VaultEntry entry) {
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
         * Waits until the person decided or the time ran out.
         *
         * @return What was decided.
         * @throws TokenPurchase.Refused If the service answers something the flow does not know, or
         *     cannot be reached.
         * @throws InterruptedException If interrupted while waiting.
         */
        DeviceGrant.Outcome await() throws TokenPurchase.Refused, InterruptedException;
    }

    /**
     * Returns how a service is reached for a grant: the account's trusted certificates, and no
     * redirect followed, since a redirect would carry the request to a host nobody named.
     *
     * @param context Where the account's certificates are.
     * @return The client.
     */
    static java.net.http.HttpClient http(PoreloContext context) {
        return org.fuin.porelo.core.net.TrustedCertificates.builder(
                        org.fuin.porelo.core.net.TrustedCertificates.file(context.paths().xdg()))
                .connectTimeout(context.limits().services(java.time.Duration.ofSeconds(30)))
                .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
                .build();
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
     *     setting.
     * @throws TokenPurchase.Refused If an entry naming only its service cannot be completed.
     */
    public static Flow flowFor(PoreloContext context, String name) throws TokenPurchase.Refused {
        final java.net.http.HttpClient http = http(context);
        ServiceRegistration.complete(context, name, http);
        final VaultEntry entry = context.credentials().get(name);
        if (entry != null && DeviceGrant.KIND.equals(entry.type())) {
            final DeviceGrant grant =
                    new DeviceGrant(DeviceGrant.Client.of(entry.value(), entry.settings()), http)
                            .limitedBy(context.limits());
            return new Flow() {

                private DeviceGrant.@org.jspecify.annotations.Nullable Started started;

                @Override
                public Shown start() throws TokenPurchase.Refused {
                    final DeviceGrant.Started now = grant.start();
                    started = now;
                    return new Shown(now.link(), now.userCode(), 0, now.expiresIn());
                }

                @Override
                public DeviceGrant.Outcome await()
                        throws TokenPurchase.Refused, InterruptedException {
                    return grant.await(
                            java.util.Objects.requireNonNull(started),
                            duration -> Thread.sleep(duration));
                }
            };
        }
        if (entry != null && CodeGrant.KIND.equals(entry.type())) {
            final CodeGrant grant =
                    new CodeGrant(CodeGrant.Client.of(entry.value(), entry.settings()), http)
                            .limitedBy(context.limits());
            return new Flow() {

                private CodeGrant.@org.jspecify.annotations.Nullable Started started;

                @Override
                public Shown start() throws TokenPurchase.Refused {
                    final CodeGrant.Started now = grant.start(REDIRECT_WAIT);
                    started = now;
                    return new Shown(now.link(), "", now.port(), now.expiresIn());
                }

                @Override
                public DeviceGrant.Outcome await()
                        throws TokenPurchase.Refused, InterruptedException {
                    return grant.await(java.util.Objects.requireNonNull(started));
                }
            };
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
