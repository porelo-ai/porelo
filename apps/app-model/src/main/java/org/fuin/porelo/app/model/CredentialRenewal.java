package org.fuin.porelo.app.model;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialFieldsChanged;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.process.ToTheEnd;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.vault.oauth.Grants;
import org.fuin.porelo.vault.oauth.TokenPurchase;
import org.jspecify.annotations.Nullable;

/**
 * Gives out the token of a credential a sign-in granted, renewing it with its refresh token when it
 * is due, as a provider's sign-in is renewed.
 *
 * <p>The refresh token is a part of the credential's secret, and the record names where and as
 * which client it is renewed ({@value Credential#TOKEN_URL}, {@value Credential#CLIENT_ID}). The
 * renewal happens inside one update of the vault, under its lock, which spans processes: the forge
 * may rotate the refresh token on every renewal, so two renewals with the same one would spend it
 * for each other. Whoever takes the lock first renews and writes the new token, its end and the
 * rotated refresh token back; whoever comes second finds a token that is good. The record is never
 * rewritten: the secret stays bound to the fields it was stored for.
 *
 * <p>What leaves is the token alone, as a one-value secret; the refresh token never does.
 */
final class CredentialRenewal {

    private final PoreloContext context;

    private final Clock clock;

    CredentialRenewal(final PoreloContext context) {
        this(context, Clock.systemUTC());
    }

    CredentialRenewal(final PoreloContext context, final Clock clock) {
        this.context = context;
        this.clock = clock;
    }

    /**
     * Returns the entry a use reads: the token alone, renewed first when its end is near.
     *
     * @param credential The record the secret is bound to.
     * @param held What the vault holds for it, already checked against the record.
     * @param opener Opens the vault, for writing a renewal back.
     * @return The entry whose value is the token; {@code held} itself for a one-value secret.
     * @throws CredentialFieldsChanged When the record was replaced since the secret was read: what
     *     lies in the vault is then another record's, and nothing of it is lent or written.
     * @throws CredentialRefusal {@code CREDENTIAL_ENDED} when the forge no longer honors the
     *     sign-in, naming the credential and what the person does; {@code CREDENTIAL_UNAVAILABLE}
     *     when the renewal could not be made now and the token has ended.
     */
    VaultEntry usable(
            final Credential credential, final VaultEntry held, final VaultFile.Opener opener) {
        if (!CredentialSecrets.isParts(held)) {
            return held;
        }
        final Map<String, String> parts = CredentialSecrets.parts(held);
        if (!renewable(credential, parts) || !due(parts)) {
            return alone(held, parts);
        }
        // A forge that rotates its tokens has taken the old one back once it answers: what it gave
        // is written although nobody waits for it any more.
        return ToTheEnd.of(RuntimeException.class, () -> renewed(credential, held, parts, opener));
    }

    private VaultEntry renewed(
            final Credential credential,
            final VaultEntry held,
            final Map<String, String> parts,
            final VaultFile.Opener opener) {
        final AtomicReference<Map<String, String>> now = new AtomicReference<>(parts);
        final RuntimeException[] refused = new RuntimeException[1];
        context.vault()
                .update(
                        opener,
                        entries -> {
                            final VaultEntry current = entries.get(credential.vaultName());
                            if (current == null || !CredentialSecrets.isParts(current)) {
                                refused[0] = ended(credential, "its secret is gone from the vault");
                                return entries;
                            }
                            try {
                                // The id may have been replaced since the secret was read: what
                                // lies
                                // there now is lent, renewed or written over only as this record's.
                                CredentialSecrets.release(credential, current);
                            } catch (final CredentialRefusal ex) {
                                refused[0] = ex;
                                return entries;
                            }
                            final Map<String, String> inVault = CredentialSecrets.parts(current);
                            if (!due(inVault)) {
                                // Renewed by another process while this one waited for the lock.
                                now.set(inVault);
                                return entries;
                            }
                            try {
                                final Map<String, String> renewed = renew(credential, inVault);
                                entries.put(credential.vaultName(), rebound(credential, renewed));
                                now.set(renewed);
                            } catch (final TokenPurchase.Ended ex) {
                                refused[0] = ended(credential, ex.getMessage());
                            } catch (final TokenPurchase.Refused ex) {
                                if (hasNotEnded(inVault)) {
                                    // A forge that cannot be asked now: the token still holds.
                                    now.set(inVault);
                                } else {
                                    refused[0] = unavailable(credential, ex.getMessage());
                                }
                            }
                            return entries;
                        });
        if (refused[0] != null) {
            throw refused[0];
        }
        return alone(held, java.util.Objects.requireNonNull(now.get()));
    }

    /** Whether the token's own end, as the forge named it, has not come. */
    private boolean hasNotEnded(final Map<String, String> parts) {
        final @Nullable String ends = parts.get(CredentialSecrets.EXPIRES_AT);
        if (ends == null) {
            return false;
        }
        try {
            return clock.instant().isBefore(Instant.parse(ends));
        } catch (final DateTimeParseException ex) {
            return false;
        }
    }

    private static CredentialRefusal unavailable(
            final Credential credential, final @Nullable String why) {
        return new CredentialRefusal(
                "CREDENTIAL_UNAVAILABLE",
                "the sign-in '"
                        + credential.id()
                        + "' is due for renewal and the forge could not be asked now ("
                        + why
                        + "); try again shortly");
    }

    private static boolean renewable(final Credential credential, final Map<String, String> parts) {
        return credential.parameters().containsKey(Credential.TOKEN_URL)
                && credential.parameters().containsKey(Credential.CLIENT_ID)
                && parts.containsKey(CredentialSecrets.REFRESH_TOKEN);
    }

    /** Whether the token ends within the margin; one whose end is not known is due at once. */
    private boolean due(final Map<String, String> parts) {
        final @Nullable String ends = parts.get(CredentialSecrets.EXPIRES_AT);
        if (ends == null) {
            return true;
        }
        try {
            return !clock.instant().isBefore(Instant.parse(ends).minus(TokenPurchase.MARGIN));
        } catch (final DateTimeParseException ex) {
            return true;
        }
    }

    private Map<String, String> renew(final Credential credential, final Map<String, String> parts)
            throws TokenPurchase.Refused {
        final String refreshToken = parts.get(CredentialSecrets.REFRESH_TOKEN);
        final String url = credential.parameters().get(Credential.TOKEN_URL);
        final String client = credential.parameters().get(Credential.CLIENT_ID);
        if (refreshToken == null || url == null || client == null || !Grants.secure(url)) {
            throw new TokenPurchase.Ended("its token address is not https");
        }
        final String[] rotated = {refreshToken};
        final TokenPurchase purchase =
                new TokenPurchase(
                                new TokenPurchase.Refresh(
                                        url, client, null, refreshToken, next -> rotated[0] = next),
                                new org.fuin.porelo.vault.oauth.OAuthHttp(
                                        http(), credential.instance().adapter()),
                                clock)
                        .limitedBy(context.limits());
        final String token;
        try {
            token = purchase.current();
        } catch (final TokenPurchase.Ended ex) {
            throw new TokenPurchase.Ended(
                    "the forge no longer honors the sign-in (revoked or expired)");
        }
        final Map<String, String> next = new LinkedHashMap<>();
        next.put(CredentialSecrets.TOKEN, token);
        next.put(CredentialSecrets.REFRESH_TOKEN, rotated[0]);
        next.put(
                CredentialSecrets.EXPIRES_AT,
                purchase.goodUntil().plus(TokenPurchase.MARGIN).toString());
        return next;
    }

    private static VaultEntry rebound(
            final Credential credential, final Map<String, String> parts) {
        return CredentialSecrets.bind(credential, parts);
    }

    private static VaultEntry alone(final VaultEntry held, final Map<String, String> parts) {
        final String token = parts.get(CredentialSecrets.TOKEN);
        if (token == null || token.isBlank()) {
            throw new CredentialRefusal(
                    "MISSING_VALUE", "the secret holds no " + CredentialSecrets.TOKEN + " part");
        }
        final Map<String, String> settings = new LinkedHashMap<>(held.settings());
        settings.put("secret_form", "value");
        return new VaultEntry(token, held.type(), settings);
    }

    private static CredentialRefusal ended(
            final Credential credential, final @Nullable String why) {
        return new CredentialRefusal(
                "CREDENTIAL_ENDED",
                "the sign-in '"
                        + credential.id()
                        + "' could not be renewed ("
                        + why
                        + "); sign in again with 'porelo credentials sign-in --instance "
                        + credential.instance().adapter()
                        + "@"
                        + credential.instance().address()
                        + " --id "
                        + credential.id()
                        + (credential.account() == null
                                ? ""
                                : " --account " + credential.account().login())
                        + "'");
    }

    private org.fuin.porelo.forge.http.Http http() {
        return org.fuin.porelo.core.net.TrustedCertificates.http(
                org.fuin.porelo.core.net.TrustedCertificates.file(context.paths().xdg()),
                context.limits().services(Duration.ofSeconds(30)),
                org.fuin.porelo.core.process.RunningTelemetry.observer());
    }
}
