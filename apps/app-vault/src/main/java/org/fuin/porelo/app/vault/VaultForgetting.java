package org.fuin.porelo.app.vault;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.VaultShare;
import org.fuin.porelo.app.base.KernelHostShare;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.wire.LimitFactors;

/** Forgets every cached way into a vault, including the daemon's host share. */
public final class VaultForgetting {
    /** How often the keyring is asked to forget, at the retries factor 1.0. */
    private static final int FORGET_TRIES = 3;

    /** The pause before it is asked again, at the retries factor 1.0. */
    private static final java.time.Duration FORGET_PAUSE = java.time.Duration.ofMillis(200);

    private final Supplier<KernelKeyring.Forgotten> passphraseForget;
    private final Supplier<KernelKeyring.Forgotten> shareForget;
    private final Supplier<KernelKeyring.Forgotten> hostShareForget;
    private final BooleanSupplier hostForget;
    private final LimitFactors limits;

    /** Uses the context's keyring names and host-vault access. */
    public VaultForgetting(PoreloContext context) {
        this(context, KernelKeyring.available());
    }

    private VaultForgetting(PoreloContext context, boolean available) {
        this(
                () ->
                        available
                                ? new KernelKeyring(context.paths().vault().vaultKeyringKey())
                                        .forget()
                                : KernelKeyring.Forgotten.NOTHING_CACHED,
                () ->
                        available
                                ? VaultShare.forget(context.paths().vault().vaultShareKeyringKey())
                                : KernelKeyring.Forgotten.NOTHING_CACHED,
                new KernelHostShare(context.paths())::forget,
                context::forgetHostVault,
                context.limits());
    }

    /** Public for the tests that use it, which live in another package. */
    public VaultForgetting(
            Supplier<KernelKeyring.Forgotten> passphraseForget,
            Supplier<KernelKeyring.Forgotten> shareForget,
            Supplier<KernelKeyring.Forgotten> hostShareForget,
            BooleanSupplier hostForget,
            LimitFactors limits) {
        this.passphraseForget = passphraseForget;
        this.shareForget = shareForget;
        this.hostShareForget = hostShareForget;
        this.hostForget = hostForget;
        this.limits = limits;
    }

    /** Tries all access paths and refuses to report an unknown state as locked. */
    public KernelKeyring.Forgotten forget() {
        boolean hostShare = false;
        org.fuin.porelo.vault.VaultException unavailable = null;
        final KernelKeyring.Forgotten passphrase = forgetRetried(passphraseForget, limits);
        final KernelKeyring.Forgotten share = forgetRetried(shareForget, limits);
        // Before the daemon is asked, which may not run: a daemon starting now finds no share.
        final KernelKeyring.Forgotten kept = forgetRetried(hostShareForget, limits);
        try {
            hostShare = hostForget.getAsBoolean();
        } catch (org.fuin.porelo.vault.VaultException ex) {
            unavailable = ex;
        }
        if (unavailable != null) {
            throw new org.fuin.porelo.vault.VaultException(
                    unavailable.getMessage()
                            + "; local keyring passphrase: "
                            + passphrase
                            + ", device share: "
                            + share
                            + ", host share: "
                            + kept
                            + "; retry 'porelo vault lock'",
                    unavailable);
        }
        if (passphrase == KernelKeyring.Forgotten.UNKNOWN
                || share == KernelKeyring.Forgotten.UNKNOWN
                || kept == KernelKeyring.Forgotten.UNKNOWN) {
            return KernelKeyring.Forgotten.UNKNOWN;
        }
        return hostShare
                        || passphrase == KernelKeyring.Forgotten.CLEARED
                        || share == KernelKeyring.Forgotten.CLEARED
                        || kept == KernelKeyring.Forgotten.CLEARED
                ? KernelKeyring.Forgotten.CLEARED
                : KernelKeyring.Forgotten.NOTHING_CACHED;
    }

    /**
     * Forgets through the keyring, asking again when it did not answer: three tries, a moment
     * apart, times the retries factor.
     *
     * @param forget One try.
     * @param limits The factors the tries and the pause between them follow.
     * @return The first answer that is not {@code UNKNOWN}, or {@code UNKNOWN} after the last try.
     */
    public static KernelKeyring.Forgotten forgetRetried(
            final java.util.function.Supplier<KernelKeyring.Forgotten> forget,
            final org.fuin.porelo.wire.LimitFactors limits) {
        final int most = limits.tries(FORGET_TRIES);
        final java.time.Duration pause = limits.retryPause(FORGET_PAUSE);
        KernelKeyring.Forgotten answer = forget.get();
        for (int tries = 1; answer == KernelKeyring.Forgotten.UNKNOWN && tries < most; tries++) {
            try {
                Thread.sleep(pause);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                return answer;
            }
            answer = forget.get();
        }
        return answer;
    }
}
