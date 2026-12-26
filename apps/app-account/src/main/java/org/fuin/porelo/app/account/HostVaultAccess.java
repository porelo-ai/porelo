package org.fuin.porelo.app.account;

import java.util.function.Supplier;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.LimitFactors;

/** The daemon's volatile opening share for a vault with no passphrase slot. */
public interface HostVaultAccess {
    /**
     * Returns access following the account's time limit factors when needed.
     *
     * <p>Access with no timed calls returns itself without reading the factors.
     *
     * @param limits The account's factors, read only when needed.
     * @return The access following those factors.
     */
    default HostVaultAccess following(Supplier<LimitFactors> limits) {
        return this;
    }

    /**
     * Returns access bound to the context's vault.
     *
     * <p>Access needing no local binding returns itself.
     *
     * @param vault The context's vault.
     * @return The access bound to that vault.
     */
    default HostVaultAccess boundTo(VaultFile vault) {
        return this;
    }

    /** Keeps a verified share until lock, clear or reboot. */
    void keep(byte[] share);

    /** Reports whether a share is held, without copying it. */
    boolean isOpen();

    /** Returns a temporary copy, which the caller must erase. */
    byte[] share();

    /** Takes the open state and a temporary copy in the same owner transaction. */
    default java.util.Optional<byte[]> held() {
        synchronized (this) {
            return isOpen() ? java.util.Optional.of(share()) : java.util.Optional.empty();
        }
    }

    /** Erases the held share, returning whether one was held. */
    boolean forget();
}
