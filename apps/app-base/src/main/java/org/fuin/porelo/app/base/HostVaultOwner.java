package org.fuin.porelo.app.base;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import org.fuin.porelo.app.account.HostVaultAccess;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.LockedSecret;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;
import org.jspecify.annotations.Nullable;

/**
 * Owns the daemon's share, bound to the vault and serialized with lock and clear.
 *
 * <p>Its keeper's copy changes only inside this owner's monitor, so no late write follows a lock.
 */
public final class HostVaultOwner implements HostVaultAccess, AutoCloseable {

    /** Where a host vault's opening share outlives the daemon's process, until lock or reboot. */
    public interface Keeper {

        /** Keeps nothing, so a share ends with the process that holds it. */
        Keeper NONE =
                new Keeper() {
                    @Override
                    public void keep(final Kept share) {
                        // The process's own copy is the only one.
                    }

                    @Override
                    public Optional<Kept> held() {
                        return Optional.empty();
                    }

                    @Override
                    public KernelKeyring.Forgotten forget() {
                        return KernelKeyring.Forgotten.NOTHING_CACHED;
                    }
                };

        /**
         * A share and what it was verified against.
         *
         * @param path The vault's resolved path.
         * @param identity The digest of the keyslot it opened.
         * @param share The share, for the receiver to erase.
         */
        record Kept(String path, String identity, byte[] share) {
            @Override
            public String toString() {
                return "host vault share for " + path;
            }
        }

        /**
         * Keeps a verified share, replacing any earlier one.
         *
         * @param share The share, which the caller still erases.
         * @throws VaultException If it cannot be kept.
         */
        void keep(Kept share);

        /**
         * Returns the share kept, unchecked.
         *
         * @return It, or empty when none is.
         * @throws VaultException If what is kept is no share.
         */
        Optional<Kept> held();

        /**
         * Erases the share.
         *
         * @return What was established.
         */
        KernelKeyring.Forgotten forget();
    }

    private @Nullable LockedSecret secret;
    private @Nullable VaultFile vault;
    private @Nullable Path openedPath;
    private @Nullable String identity;
    private boolean closed;
    private long generation;
    private final Runnable invalidated;
    private final Keeper keeper;

    /** Creates an owner holding nothing. */
    public HostVaultOwner() {
        this(() -> {});
    }

    /** Creates an owner that drops any decrypted cache whenever it forgets. */
    public HostVaultOwner(Runnable invalidated) {
        this(invalidated, Keeper.NONE);
    }

    /**
     * Creates an owner whose share also stays with a keeper after the owner closes.
     *
     * @param invalidated Drops any decrypted cache.
     * @param keeper Keeps the share past this process.
     */
    public HostVaultOwner(Runnable invalidated, Keeper keeper) {
        this.invalidated = invalidated;
        this.keeper = keeper;
    }

    /** Binds this owner to its context's vault before it can accept a share. */
    public synchronized void bind(VaultFile value) {
        if (vault != null && !vault.path().equals(value.path())) {
            throw new VaultException("The host vault owner is already bound to another vault");
        }
        vault = value;
    }

    @Override
    public HostVaultOwner boundTo(VaultFile value) {
        bind(value);
        return this;
    }

    @Override
    public void keep(byte[] share) {
        final long before;
        final VaultFile file;
        try {
            synchronized (this) {
                if (closed) {
                    throw new VaultException("The host vault owner has stopped");
                }
                erase();
                if (share.length != 32) {
                    throw new VaultException("A host vault share is 32 bytes");
                }
                file = bound();
                before = generation;
            }
        } finally {
            invalidated.run();
        }
        final Keeper.Kept verified = verified(file, share);
        synchronized (this) {
            if (closed || generation != before) {
                throw new VaultException("The host vault was locked during unlock; unlock again");
            }
            requireUnchanged(file, verified);
            open(verified, true);
        }
    }

    /**
     * Takes back the share a closed or ended owner left with the keeper, through the checks of
     * {@link #keep}; one that no longer fits is erased.
     *
     * @throws VaultException If a share that does not fit cannot be erased.
     */
    public void restore() {
        final long before;
        final VaultFile file;
        synchronized (this) {
            if (closed || secret != null) return;
            file = bound();
            before = generation;
        }
        byte[] share = null;
        try {
            final Keeper.Kept kept = keeper.held().orElse(null);
            if (kept == null) return;
            share = kept.share();
            final Keeper.Kept verified = verified(file, share);
            if (!verified.path().equals(kept.path())
                    || !verified.identity().equals(kept.identity())) {
                throw new VaultException("The kept share belongs to another host vault");
            }
            synchronized (this) {
                // A lock meanwhile has erased the keeper's copy, and this one ends here.
                if (closed || generation != before) return;
                requireUnchanged(file, verified);
                open(verified, false);
            }
        } catch (RuntimeException ex) {
            // Whatever a damaged file throws, it must not keep the daemon from starting.
            synchronized (this) {
                if (generation == before) erase();
            }
        } finally {
            if (share != null) java.util.Arrays.fill(share, (byte) 0);
        }
    }

    private VaultFile bound() {
        return java.util.Objects.requireNonNull(vault, "An owner must be bound before unlocking");
    }

    private static Keeper.Kept verified(VaultFile file, byte[] share) {
        final Path path = realPath(file);
        if (!file.isHostVault()) {
            throw new org.fuin.porelo.vault.NotAHostVaultException();
        }
        final String identity = file.shareIdentity(share);
        file.read(share);
        return new Keeper.Kept(path.toString(), identity, share);
    }

    private static void requireUnchanged(VaultFile file, Keeper.Kept verified) {
        if (!file.isHostVault()) throw new org.fuin.porelo.vault.NotAHostVaultException();
        if (!verified.path().equals(realPath(file).toString())
                || !file.hasKeyIdentity(verified.identity())) {
            throw new VaultException("The host vault changed during unlock; unlock again");
        }
    }

    /** Holds a verified share; the caller has this monitor and has checked the generation. */
    private void open(Keeper.Kept verified, boolean keep) {
        release();
        final LockedSecret opened = new LockedSecret(verified.share());
        try {
            if (keep) hand(verified);
        } catch (RuntimeException ex) {
            opened.close();
            throw ex;
        }
        secret = opened;
        openedPath = Path.of(verified.path());
        identity = verified.identity();
    }

    /** Hands the share to the keeper; one that refuses leaves it in this process alone. */
    private void hand(Keeper.Kept verified) {
        try {
            keeper.keep(verified);
        } catch (VaultException ex) {
            // Only a refusal that leaves nothing behind is one a later lock can answer for.
            if (keeper.forget() == KernelKeyring.Forgotten.UNKNOWN) {
                throw new VaultException(
                        "The host vault's share could be neither kept nor erased; run 'porelo vault"
                                + " lock' and unlock again",
                        ex);
            }
        }
    }

    @Override
    public boolean isOpen() {
        boolean changed = false;
        try {
            synchronized (this) {
                if (secret == null) return false;
                if (matchesVault()) return true;
                changed = true;
                erase();
                return false;
            }
        } finally {
            if (changed) invalidated.run();
        }
    }

    private boolean matchesVault() {
        if (secret == null || vault == null || identity == null || openedPath == null) {
            return false;
        }
        try {
            return openedPath.equals(realPath(vault))
                    && vault.isHostVault()
                    && vault.hasKeyIdentity(identity);
        } catch (VaultException ex) {
            return false;
        }
    }

    @Override
    public byte[] share() {
        return held().orElseThrow(
                        () ->
                                new VaultException(
                                        "The host vault is locked; use 'porelo host unlock <host>'"));
    }

    @Override
    public Optional<byte[]> held() {
        boolean changed = false;
        try {
            synchronized (this) {
                if (secret == null) return Optional.empty();
                if (!matchesVault()) {
                    changed = true;
                    erase();
                    return Optional.empty();
                }
                return Optional.of(secret.copy());
            }
        } finally {
            if (changed) invalidated.run();
        }
    }

    @Override
    public boolean forget() {
        try {
            synchronized (this) {
                return erase();
            }
        } finally {
            // Cache reads can ask this owner while holding their own lock.
            invalidated.run();
        }
    }

    /** Erases this process's copy first, then the keeper's, and never takes silence for erased. */
    private boolean erase() {
        final boolean held = release();
        final KernelKeyring.Forgotten kept = keeper.forget();
        if (kept == KernelKeyring.Forgotten.UNKNOWN) {
            throw new VaultException(
                    "The keyring did not say whether it still holds the host vault's share; retry"
                            + " 'porelo vault lock'");
        }
        return held || kept == KernelKeyring.Forgotten.CLEARED;
    }

    /** Erases this process's copy alone. */
    private boolean release() {
        generation++;
        final LockedSecret held = secret;
        secret = null;
        identity = null;
        openedPath = null;
        if (held == null) {
            return false;
        }
        held.close();
        return true;
    }

    private static Path realPath(VaultFile file) {
        try {
            return file.path().toRealPath();
        } catch (IOException ex) {
            throw new VaultException("Cannot resolve the host vault path", ex);
        }
    }

    /** Erases this process's copy; the keeper's stays for the next owner's {@link #restore}. */
    @Override
    public void close() {
        try {
            synchronized (this) {
                closed = true;
                release();
            }
        } finally {
            invalidated.run();
        }
    }
}
