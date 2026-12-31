package org.fuin.porelo.app.base;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.kernel.HeldSignIn;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.vault.VaultEntry;
import org.jspecify.annotations.Nullable;

/**
 * A model provider's credential records read as the entries a reader of the vault knows: the token
 * as the value, the kind as the type, and the end, the renewal client and the carried values as
 * settings.
 *
 * <p>The one place that says how a provider's secret is laid out: the token alone, or named parts
 * when something is kept beside it. A secret is read only as bound to its record's present fields.
 */
public final class ProviderViews {

    /** The kinds a provider takes, a subscription's before a key's. */
    public static final List<String> KINDS = List.of("oauth", "access-token", "api-key");

    /** The secret part holding the token sent to the provider. */
    public static final String TOKEN = "token";

    /** The secret part holding the refresh token a sign-in is renewed with. */
    public static final String REFRESH = "refresh";

    /** The secret part holding the client secret a sign-in is renewed with. */
    public static final String CLIENT_SECRET = "client-secret";

    /** The record parameter naming where a sign-in is renewed. */
    public static final String TOKEN_URL = "tokenUrl";

    /** The record parameter naming the client a sign-in is renewed as. */
    public static final String CLIENT_ID = "clientId";

    /** The setting saying when the token ends, as an instant. */
    public static final String EXPIRES_AT = "expires_at";

    /** The setting naming the service's token endpoint. */
    public static final String SETTING_TOKEN_URL = "token_url";

    /** The setting naming the client the sign-in was granted to. */
    public static final String SETTING_CLIENT_ID = "client_id";

    private ProviderViews() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * The parts of a model credential's secret, read as bound to its record.
     *
     * @param token The token or key sent to the provider.
     * @param refreshToken What renews it, or {@code null}.
     * @param clientSecret The client secret it is renewed with, or {@code null}.
     * @param carried A call's fields sent beside the token, by name.
     */
    public record Lent(
            String token,
            @Nullable String refreshToken,
            @Nullable String clientSecret,
            Map<String, String> carried) {

        @Override
        public String toString() {
            // A secret is never in a line.
            return "Lent[]";
        }
    }

    /**
     * Reads the parts of a bound entry.
     *
     * @param entry The entry.
     * @return Its parts.
     */
    public static Lent parts(final VaultEntry entry) {
        if (!"parts".equals(entry.settings().get("secret_form"))) {
            return new Lent(entry.value(), null, null, Map.of());
        }
        final Map<String, String> held =
                CredentialRegistry.values(
                        java.util.Objects.requireNonNull(Json.parseExact(entry.value())));
        final Map<String, String> carried = new LinkedHashMap<>(held);
        carried.keySet().removeAll(List.of(TOKEN, REFRESH, CLIENT_SECRET));
        return new Lent(
                java.util.Objects.requireNonNull(held.get(TOKEN), "a model secret has its token"),
                held.get(REFRESH),
                held.get(CLIENT_SECRET),
                carried);
    }

    /**
     * Reads a record's secret as an entry.
     *
     * @param record The record.
     * @param lent Its secret's parts.
     * @return The entry.
     */
    public static VaultEntry view(final Credential record, final Lent lent) {
        final Map<String, String> settings = new LinkedHashMap<>(lent.carried());
        if (record.expires() != null) {
            settings.put(EXPIRES_AT, record.expires());
        }
        if (record.parameters().containsKey(TOKEN_URL)) {
            settings.put(SETTING_TOKEN_URL, record.parameters().get(TOKEN_URL));
        }
        if (record.parameters().containsKey(CLIENT_ID)) {
            settings.put(SETTING_CLIENT_ID, record.parameters().get(CLIENT_ID));
        }
        return new VaultEntry(lent.token(), record.kind(), settings);
    }

    /**
     * Reads a record's secret only as bound to the record's present fields.
     *
     * @param record The record.
     * @param entries Everything the vault holds.
     * @return The secret's parts, or empty when the vault holds none or holds one stored for other
     *     fields.
     */
    public static Optional<Lent> lend(
            final Credential record, final Map<String, VaultEntry> entries) {
        try {
            return CredentialSecrets.secret(entries, record).map(ProviderViews::parts);
        } catch (CredentialRefusal ex) {
            return Optional.empty();
        }
    }

    /**
     * Says whether a record is of a provider: its instance is the provider at its upstream.
     *
     * @param provider The provider.
     * @param record The record.
     * @return Whether it is.
     */
    public static boolean of(final ProviderDefinition provider, final Credential record) {
        return record.instance().equals(instance(provider))
                && record.holder().equals(new Credential.Holder("PERSON", null))
                && record.exception() == null;
    }

    /**
     * The instance a provider is: its name as the adapter, its upstream as the address.
     *
     * @param provider The provider.
     * @return The instance.
     */
    public static Credential.Instance instance(final ProviderDefinition provider) {
        final java.net.URI upstream = java.net.URI.create(provider.upstream());
        final String path = upstream.getRawPath();
        return Credential.Instance.at(
                provider.name(),
                upstream.getScheme().toLowerCase(java.util.Locale.ROOT)
                        + "://"
                        + upstream.getRawAuthority()
                        + "/"
                        + (path == null || path.length() < 2 ? "" : path.substring(1)));
    }

    /**
     * Reads the vault's plain entries with each provider's credential in place of what its name
     * held: the entry of the provider's first kind a record keeps that has not ended for good, or
     * the first ended one where it keeps no other. An entry plainly named like a provider is not
     * that provider's credential, and is left out, also where the provider's file is refused.
     *
     * @param context The machine.
     * @return The entries, or empty when the vault is shut.
     */
    public static Optional<Map<String, VaultEntry>> readable(final PoreloContext context) {
        final Optional<Map<String, VaultEntry>> plain = context.readableCredentials();
        if (plain.isEmpty()) {
            return plain;
        }
        final org.fuin.porelo.agent.api.ProviderDirectory.Found declared =
                context.declaredProviders();
        final Map<String, ProviderDefinition> providers = declared.providers();
        final Map<String, VaultEntry> merged = new LinkedHashMap<>(plain.get());
        merged.keySet().removeIf(declared::isProvider);
        final List<Credential> records = context.credentialRegistry().all();
        final Optional<org.fuin.porelo.vault.VaultFile.Opener> opener = context.opener();
        if (opener.isEmpty() || records.isEmpty()) {
            return Optional.of(merged);
        }
        final Map<String, VaultEntry> everything =
                org.fuin.porelo.app.account.VaultReading.entries(context.vault(), opener.get());
        final java.time.Instant now = java.time.Instant.now();
        for (final ProviderDefinition provider : providers.values()) {
            kinds:
            for (final String kind : KINDS) {
                for (final Credential record : records) {
                    if (of(provider, record) && record.kind().equals(kind)) {
                        final Optional<Lent> lent = lend(record, everything);
                        if (lent.isPresent()) {
                            final VaultEntry entry = view(record, lent.get());
                            if (!HeldSignIn.endedForGood(entry, now)) {
                                merged.put(provider.name(), entry);
                                break kinds;
                            }
                            merged.putIfAbsent(provider.name(), entry);
                        }
                    }
                }
            }
        }
        return Optional.of(merged);
    }
}
