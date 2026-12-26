package org.fuin.porelo.app.model;

import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.agent.api.Credential;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.app.kernel.CredentialHeaders;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.vault.VaultEntry;

/**
 * Keeps what an agent's own sign-in left, as {@code vault login} and {@code vault import} both
 * store it.
 *
 * <p><strong>Everything the agent handed over, not only the token.</strong> Both used to keep the
 * value and its type and drop the rest, so a subscription's refresh token never reached the vault
 * and the credential died with its access token, hours after the sign-in. Now:
 *
 * <ul>
 *   <li>the access token is the entry, as before;
 *   <li>when it ends, where it is renewed and the client it was granted to are the entry's settings
 *       ({@value #EXPIRES_AT}, {@value #TOKEN_URL}, {@value #CLIENT_ID}) - none of them a secret,
 *       so {@code vault list} may show them;
 *   <li>the refresh token is kept hidden beside it, as {@code vault authorize} keeps a grant, and
 *       the broker renews with it on the host ({@link LoginRenewal}).
 * </ul>
 *
 * <strong>Only for a sign-in that is Porelo's alone.</strong> {@code vault login} signs in in a
 * throwaway container, so nobody else holds that refresh token. {@code vault import} copies what
 * the agent on this machine keeps using: renewing that copy would spend the refresh token the
 * developer's own session renews with - the service rotates it - and end that session. An import
 * keeps the expiry and is never renewed.
 */
public final class LoginCredentials {

    /** The setting saying when the access token ends, as an instant. */
    public static final String EXPIRES_AT = CredentialLifetime.EXPIRES_AT;

    /** The setting naming the service's token endpoint. */
    static final String TOKEN_URL = ProviderViews.SETTING_TOKEN_URL;

    /** The setting naming the client the sign-in was granted to. */
    static final String CLIENT_ID = ProviderViews.SETTING_CLIENT_ID;

    /** The type of the hidden companion holding the refresh token. */
    public static final String REFRESH = "refresh-token";

    /** The type of the hidden companion holding the client secret. */
    static final String CLIENT_SECRET = "client-secret";

    private LoginCredentials() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Puts a credential and what renews it into the vault's entries, replacing what the name held.
     *
     * @param entries The vault's entries, changed in place.
     * @param key The name it is kept under.
     * @param value What the agent's sign-in left.
     * @param own Whether the sign-in is Porelo's alone, so that the broker may renew it.
     */
    static void put(
            final Map<String, VaultEntry> entries,
            final String key,
            final Credential value,
            final boolean own) {
        put(entries, key, value, own, java.util.Set.of());
    }

    /**
     * Puts a credential and what renews it into the vault's entries, keeping the attributes its
     * provider sends beside the token as settings.
     *
     * @param entries The vault's entries, changed in place.
     * @param key The name it is kept under.
     * @param value What the agent's sign-in left.
     * @param own Whether the sign-in is Porelo's alone, so that the broker may renew it.
     * @param kept The attributes kept as settings, as the provider's {@code credential_headers}
     *     name them; none of them a secret.
     */
    public static void put(
            final Map<String, VaultEntry> entries,
            final String key,
            final Credential value,
            final boolean own,
            final java.util.Set<String> kept) {
        final Map<String, String> settings = new LinkedHashMap<>();
        for (final String name : kept) {
            final String attribute = value.attributes().get(name);
            // Settings are printed; a value too long or unprintable for a header is a token.
            if (CredentialHeaders.usable(attribute)) {
                settings.put(name, java.util.Objects.requireNonNull(attribute));
            }
        }
        final String expires = value.attributes().get(Credential.EXPIRES_AT);
        if (expires != null && expires.matches("\\d{1,15}")) {
            settings.put(
                    EXPIRES_AT, java.time.Instant.ofEpochMilli(Long.parseLong(expires)).toString());
        }
        final String refresh = value.attributes().get(Credential.REFRESH_TOKEN);
        final String url = value.attributes().get(Credential.TOKEN_URL);
        final String client = value.attributes().get(Credential.CLIENT_ID);
        final boolean renewable =
                own
                        && refresh != null
                        && !refresh.isBlank()
                        && url != null
                        && client != null
                        && org.fuin.porelo.vault.oauth.Grants.secure(url);
        if (renewable) {
            settings.put(TOKEN_URL, url);
            settings.put(CLIENT_ID, client);
        }
        entries.put(key, new VaultEntry(value.secret(), value.type(), settings));
        final String secret = value.attributes().get(Credential.CLIENT_SECRET);
        if (renewable) {
            entries.put(
                    TaskSecrets.GRANT_PREFIX + key,
                    new VaultEntry(java.util.Objects.requireNonNull(refresh), REFRESH));
            if (secret != null && !secret.isBlank()) {
                entries.put(
                        TaskSecrets.CLIENT_SECRET_PREFIX + key,
                        new VaultEntry(secret, CLIENT_SECRET));
            } else {
                entries.remove(TaskSecrets.CLIENT_SECRET_PREFIX + key);
            }
        } else {
            // A sign-in with nothing to renew it replaces one that had: the old refresh token is
            // not this one's.
            entries.remove(TaskSecrets.GRANT_PREFIX + key);
            entries.remove(TaskSecrets.CLIENT_SECRET_PREFIX + key);
        }
    }

    /**
     * Keeps what an agent's sign-in left: as the provider's record when the name is a declared
     * provider's, else as vault entries under the name.
     *
     * @param context The machine.
     * @param way What opens the vault.
     * @param key The name the sign-in is for: a provider's, or an agent's that brokers none.
     * @param value What the agent's sign-in left.
     * @param own Whether the sign-in is Porelo's alone, so that the broker may renew it.
     * @param kept The attributes kept beside the token.
     * @param guard Asked inside the vault's update for a name that is no provider's, with its
     *     entries before the sign-in is put; returns whether to put it, or {@code null} for always.
     * @return The entry the sign-in is kept as, which holds its token.
     * @throws org.fuin.porelo.vault.VaultException When the vault or the records cannot be written,
     *     or the name is a provider's whose file is refused.
     */
    public static VaultEntry keep(
            final PoreloContext context,
            final org.fuin.porelo.vault.VaultFile.Opener way,
            final String key,
            final Credential value,
            final boolean own,
            final java.util.Set<String> kept) {
        final org.fuin.porelo.agent.api.ProviderDirectory.Found declared =
                context.declaredProviders();
        final String refusal = declared.refusal(key);
        if (refusal != null) {
            throw new org.fuin.porelo.vault.VaultException("cannot keep the sign-in: " + refusal);
        }
        final Map<String, VaultEntry> scratch = new LinkedHashMap<>();
        put(scratch, key, value, own, kept);
        final org.fuin.porelo.agent.api.ProviderDefinition provider = declared.providers().get(key);
        try {
            if (provider != null) {
                new ProviderCredentials(context).keep(provider, scratch, key, way);
            } else {
                context.vault()
                        .update(
                                way,
                                entries -> {
                                    put(entries, key, value, own, kept);
                                    return entries;
                                });
            }
        } catch (java.io.IOException ex) {
            throw new org.fuin.porelo.vault.VaultException(
                    "cannot keep the sign-in: " + ex.getMessage());
        }
        return java.util.Objects.requireNonNull(scratch.get(key), "put stores the key");
    }

    /**
     * Returns the attributes a provider sends beside the token, which a stored sign-in keeps.
     *
     * @param selection The provider the credential is stored for, or {@code null} for none.
     * @return The settings its {@code credential_headers} are filled from.
     */
    public static java.util.Set<String> kept(
            final @org.jspecify.annotations.Nullable SelectedProvider selection) {
        return selection == null
                ? java.util.Set.of()
                : java.util.Set.copyOf(selection.definition().credentialHeaders().values());
    }

    /**
     * Whether an entry is a sign-in the broker can renew: it names where and as whom.
     *
     * @param entry The entry.
     * @return Whether it can be renewed, given its refresh token.
     */
    public static boolean renewable(final VaultEntry entry) {
        return entry.settings().containsKey(TOKEN_URL) && entry.settings().containsKey(CLIENT_ID);
    }
}
