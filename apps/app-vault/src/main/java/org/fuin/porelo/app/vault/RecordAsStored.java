package org.fuin.porelo.app.vault;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.HeldSignIn;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.vault.oauth.TokenPurchase;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * A provider's key or sign-in that nothing here renews, for the broker: used until its recorded
 * end, and replaced by what a person stores in its place while the task runs. One that is renewed
 * is {@link RecordRenewal}'s.
 *
 * <p><strong>The vault is opened only when the records were written since</strong>, or, once there
 * is nothing usable, from time to time. What is held stays usable when the vault is shut or the
 * record is gone, as a running task keeps its credential.
 */
final class RecordAsStored implements RecordSource {

    private final PoreloContext context;

    /** As the broker was given it: only a record of the same binding takes its place. */
    private final Credential record;

    /** The command a refusal over a shut vault names. */
    private final String unlock;

    private final Clock clock;

    /** How long a failed look is answered from memory while nothing is stored. */
    private final Duration held;

    private VaultEntry entry;

    private RecordsState looked;

    private Instant lookAgain = Instant.MIN;

    private TokenPurchase.@Nullable Refused failed;

    /**
     * Constructor, starting from what the record holds.
     *
     * @param context The machine.
     * @param held The record and its secret as the broker started.
     * @param read The records' state from before {@code held} was read.
     * @param unlock The command that opens a shut vault.
     * @param clock The time.
     * @param limits The factors its waits follow.
     */
    RecordAsStored(
            final PoreloContext context,
            final ProviderCredentials.Held held,
            final RecordsState read,
            final String unlock,
            final Clock clock,
            final LimitFactors limits) {
        this.context = context;
        this.record = held.record();
        this.entry = held.view();
        this.looked = read;
        this.unlock = unlock;
        this.clock = clock;
        this.held = limits.polling(LoginRenewal.FAILURE_HELD);
    }

    @Override
    public synchronized VaultEntry entry() throws TokenPurchase.Refused {
        Instant now = clock.instant();
        // From before the look: records written during it are looked at again.
        final RecordsState written = RecordsState.of(context);
        final boolean wanting = failed != null || HeldSignIn.endedForGood(entry, now);
        if (!written.equals(looked) || wanting && !now.isBefore(lookAgain)) {
            looked = written;
            lookAgain = now.plus(held);
            look();
            // The look waits for the records and opens the vault, and an end may pass meanwhile.
            now = clock.instant();
        }
        if (!HeldSignIn.endedForGood(entry, now)) {
            return entry;
        }
        // Never an Ended: that asks people for an authorization, which a plain end is not.
        throw failed != null ? failed : new TokenPurchase.Refused(ended());
    }

    private void look() {
        final String provider = record.instance().adapter();
        failed = null;
        try {
            final VaultFile.Opener way = context.opener().orElse(null);
            if (way == null) {
                failed =
                        new TokenPurchase.Refused(
                                ended()
                                        + "; the vault is locked, so a new one cannot be read: run '"
                                        + unlock
                                        + "'");
                return;
            }
            entry = new ProviderCredentials(context).standing(record, way).view();
        } catch (final IOException | CredentialException | VaultException ex) {
            failed = new TokenPurchase.Refused(why(provider, ex), ex);
        }
    }

    private String why(final String provider, final Exception cause) {
        try {
            if (RecordsState.replaced(context, record)) {
                return RecordsState.notTaken(provider);
            }
        } catch (final IOException | CredentialException ex) {
            // Said as what failed first.
        }
        return ended() + "; no new one could be read: " + cause.getMessage();
    }

    /**
     * Says that what is held ended, and what stores one that takes its place here: a token alone,
     * as an agent's sign-in with its own renewal is another binding, and may be another provider's.
     */
    private String ended() {
        final String provider = record.instance().adapter();
        final String kind = record.kind();
        return (ProviderCredentials.API_KEY.equals(kind) ? "the key for '" : "the sign-in for '")
                + provider
                + "' has ended and nothing here can renew it; store a new one with 'porelo vault put "
                + provider
                + " --type "
                + kind
                + "'";
    }
}
