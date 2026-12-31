package org.fuin.porelo.app.vault;

import java.io.IOException;
import java.io.PrintWriter;
import java.time.Clock;
import java.time.Instant;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.oauth.TokenPurchase;
import org.jspecify.annotations.Nullable;

/**
 * Keeps a provider's sign-in record working past its token's end, on the host, for the broker.
 *
 * <p><strong>The stored token is used until shortly before it ends</strong>, so a task started
 * right after a sign-in renews nothing. The renewal happens inside {@link
 * ProviderCredentials#renew}, one vault update under the records' lock, which spans processes:
 * every running task has a broker of its own and the service rotates the refresh token on each
 * renewal, so whoever takes the lock first renews and writes the token, its end and the rotated
 * refresh token back, and whoever comes second finds a token that is good and takes it. The record
 * stays the one given out; only the secret's parts and {@code expires} change.
 */
final class RecordRenewal implements RecordSource {

    /** How long a failed renewal is answered from memory. */
    static final java.time.Duration FAILURE_HELD = LoginRenewal.FAILURE_HELD;

    private final PoreloContext context;

    private final Credential record;

    private final org.fuin.porelo.forge.http.Http http;

    private final Clock clock;

    private final PrintWriter err;

    private final org.fuin.porelo.wire.LimitFactors limits;

    private final java.time.Duration failureHeld;

    /** The token with what is sent beside it, from one reading. */
    private VaultEntry entry;

    private Instant good;

    private TokenPurchase.@Nullable Refused failed;

    private Instant failedUntil = Instant.MIN;

    /** The records as they were when the renewal failed. */
    private @Nullable RecordsState failedAt;

    /**
     * Constructor, starting from what the record holds.
     *
     * @param context The machine.
     * @param held The record and its secret as the broker started.
     * @param http How the service is reached.
     * @param clock The time.
     * @param err The broker's standard error, where a completed renewal is reported.
     * @param limits The factors its purchases' time limits follow.
     */
    RecordRenewal(
            final PoreloContext context,
            final ProviderCredentials.Held held,
            final org.fuin.porelo.forge.http.Http http,
            final Clock clock,
            final PrintWriter err,
            final org.fuin.porelo.wire.LimitFactors limits) {
        this.context = context;
        this.record = held.record();
        this.http = http;
        this.clock = clock;
        this.err = err;
        this.limits = limits;
        this.failureHeld = limits.polling(FAILURE_HELD);
        this.entry = held.view();
        this.good =
                record.expires() == null
                        ? Instant.MIN
                        : Instant.parse(record.expires()).minus(TokenPurchase.MARGIN);
    }

    /**
     * Returns the record with its current token, renewing it on the host when it is due.
     *
     * @return The record as an entry reads, its token usable.
     * @throws TokenPurchase.Refused If the sign-in could not be renewed.
     */
    @Override
    public synchronized VaultEntry entry() throws TokenPurchase.Refused {
        if (clock.instant().isBefore(good)) {
            return entry;
        }
        // From before the renewal: a sign-in stored during it is met by the next request.
        final RecordsState written = RecordsState.of(context);
        final TokenPurchase.Refused held = failed;
        if (held != null && clock.instant().isBefore(failedUntil) && written.equals(failedAt)) {
            // Only for a moment and until something is stored, so a sign-in made anew reaches this
            // broker without a restart.
            throw held;
        }
        try {
            renew();
        } catch (final TokenPurchase.Refused ex) {
            failed = ex;
            failedUntil = clock.instant().plus(failureHeld);
            failedAt = written;
            throw ex;
        }
        failed = null;
        return entry;
    }

    private void renew() throws TokenPurchase.Refused {
        final String name = record.instance().adapter();
        final ProviderCredentials.Renewed renewed;
        try {
            renewed =
                    new ProviderCredentials(context)
                            .renew(
                                    record,
                                    clock.instant().plus(TokenPurchase.MARGIN),
                                    context.requireOpener(),
                                    this::buy);
        } catch (final ProviderCredentials.RenewalFailed ex) {
            if (ex.getCause() instanceof TokenPurchase.Refused refused) {
                throw refused;
            }
            throw new TokenPurchase.Refused(
                    "the sign-in for '" + name + "' could not be renewed: " + ex.getMessage(), ex);
        } catch (final IOException | CredentialRefusal | org.fuin.porelo.vault.VaultException ex) {
            if (ex instanceof CredentialRefusal refusal
                    && "FIELDS_CHANGED".equals(refusal.outcome())
                    && replaced()) {
                throw new TokenPurchase.Refused(RecordsState.notTaken(name), ex);
            }
            throw new TokenPurchase.Refused(
                    "the sign-in for '" + name + "' could not be renewed: " + ex.getMessage(), ex);
        }
        entry = ProviderViews.view(record, renewed.lent());
        final Instant ends = renewed.expires();
        good = ends == null ? Instant.MIN : ends.minus(TokenPurchase.MARGIN);
        if (renewed.renewedNow() && ends != null) {
            err.println(
                    "porelo: renewed the sign-in for '"
                            + name
                            + "' on the host; it now ends "
                            + ends);
            err.flush();
        }
    }

    private boolean replaced() {
        try {
            return RecordsState.replaced(context, record);
        } catch (final IOException | CredentialException ex) {
            // Said as the renewal's own refusal.
            return false;
        }
    }

    /** Buys the new token with the refresh token and client the record's secret holds. */
    private ProviderCredentials.Renewal buy(final ProviderViews.Lent held)
            throws TokenPurchase.Refused {
        final String name = record.instance().adapter();
        final String url = record.parameters().get(ProviderCredentials.TOKEN_URL);
        final String client = record.parameters().get(ProviderCredentials.CLIENT_ID);
        final String refresh = held.refreshToken();
        // Without an agent named it would sign in to the default one's provider.
        final String remedy = "sign in to '" + name + "' again with 'porelo vault login <agent>'";
        if (refresh == null || url == null || client == null) {
            throw new TokenPurchase.Ended(
                    "the sign-in for '"
                            + name
                            + "' has ended and nothing here can renew it; "
                            + remedy);
        }
        final String[] rotated = {refresh};
        final TokenPurchase purchase =
                new TokenPurchase(
                                new TokenPurchase.Refresh(
                                        url,
                                        client,
                                        held.clientSecret(),
                                        refresh,
                                        next -> rotated[0] = next),
                                new org.fuin.porelo.vault.oauth.OAuthHttp(http, name),
                                clock)
                        .limitedBy(limits);
        final String bought;
        try {
            bought = purchase.current();
        } catch (final TokenPurchase.Ended ex) {
            throw new TokenPurchase.Ended(
                    "the sign-in for '"
                            + name
                            + "' was revoked or has expired at the service; "
                            + remedy);
        }
        return new ProviderCredentials.Renewal(
                bought, rotated[0], purchase.goodUntil().plus(TokenPurchase.MARGIN));
    }
}
