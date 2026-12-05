package org.fuin.porelo.app.vault;

import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;

/** Creates or unlocks the account's vault and keeps secrets handed in at a host's stop. */
public final class SecretsStopping {
    private final VaultFile vault;
    private final Predicate<char[]> cache;

    /**
     * Constructor.
     *
     * @param vault The account's vault.
     * @param cache Stores only a verified passphrase in the account's keyring.
     */
    public SecretsStopping(final VaultFile vault, final Predicate<char[]> cache) {
        this.vault = vault;
        this.cache = cache;
    }

    /**
     * Creates the vault before caching its passphrase.
     *
     * @param passphrase Its new passphrase.
     * @return Whether it was cached; a cache failure leaves the created vault in place.
     */
    public boolean initialize(final char[] passphrase) {
        vault.write(Map.of(), passphrase);
        return cache.test(passphrase);
    }

    /**
     * Caches only a passphrase that the existing vault accepts.
     *
     * @param passphrase What was handed in.
     * @return Whether the vault was unlocked and the passphrase cached.
     */
    public boolean unlock(final char[] passphrase) {
        if (!vault.exists() || !vault.hasPassphrase() || !vault.accepts(passphrase)) {
            return false;
        }
        return cache.test(passphrase);
    }

    /**
     * Stores prepared keys together under the vault's lock.
     *
     * @param opener Whatever opened the vault.
     * @param prepared The checked entries.
     */
    public void store(final VaultFile.Opener opener, final Map<String, VaultEntry> prepared) {
        vault.update(
                opener,
                entries -> {
                    prepared.forEach((name, entry) -> VaultPutting.replace(entries, name, entry));
                    return entries;
                });
    }

    /** Caches a verified passphrase in the account's kernel keyring. */
    static boolean cache(final PoreloContext context, final char[] passphrase) {
        return cache(
                KernelKeyring::available,
                verified ->
                        new KernelKeyring(context.paths().vault().vaultKeyringKey())
                                .store(verified, null),
                passphrase);
    }

    /**
     * Stores a passphrase through the given keyring, saying whether it was kept.
     *
     * @param available Whether the keyring can be used.
     * @param store Puts the passphrase in the keyring.
     * @param passphrase What the vault accepted.
     * @return {@code false} when the keyring is unavailable or refuses the passphrase.
     */
    static boolean cache(
            final BooleanSupplier available,
            final Consumer<char[]> store,
            final char[] passphrase) {
        if (!available.getAsBoolean()) {
            return false;
        }
        try {
            store.accept(passphrase);
            return true;
        } catch (VaultException ex) {
            return false;
        }
    }
}
