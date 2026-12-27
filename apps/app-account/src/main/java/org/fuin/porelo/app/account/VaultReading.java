package org.fuin.porelo.app.account;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;
import org.jspecify.annotations.Nullable;

/**
 * What the vault holds, for one answer: opened at the first question that needs it and never again,
 * since opening with a passphrase derives a key at the cost of a fifth of a second and 64 MiB.
 *
 * <p>It holds decrypted entries, so it lives no longer than the answer it is made for: never kept
 * in a field, and used by one thread.
 */
public final class VaultReading {

    private final VaultFile vault;

    private final Supplier<Optional<VaultFile.Opener>> opener;

    /** What opens the vault, once asked; empty for a shut one. */
    private @Nullable Optional<VaultFile.Opener> opening;

    private @Nullable Map<String, VaultEntry> entries;

    /** Why the vault could not be read, for every later question. */
    private @Nullable VaultException failed;

    VaultReading(final VaultFile vault, final Supplier<Optional<VaultFile.Opener>> opener) {
        this.vault = vault;
        this.opener = opener;
    }

    private Optional<VaultFile.Opener> opening() {
        Optional<VaultFile.Opener> asked = opening;
        if (asked == null) {
            asked = opener.get();
            opening = asked;
        }
        return asked;
    }

    private Map<String, VaultEntry> read(final VaultFile.Opener way) {
        if (failed != null) {
            throw failed;
        }
        Map<String, VaultEntry> held = entries;
        if (held == null) {
            try {
                held = vault.read(way);
            } catch (final VaultException ex) {
                failed = ex;
                throw ex;
            }
            entries = held;
        }
        return held;
    }

    /** Everything the vault holds, or empty when it is shut or cannot be read. */
    private Optional<Map<String, VaultEntry>> readable() {
        if (!vault.exists()) {
            return Optional.of(Map.of());
        }
        final Optional<VaultFile.Opener> way = opening();
        if (way.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(read(way.get()));
        } catch (final VaultException ex) {
            // A wrong passphrase or a damaged file. Unreadable rather than empty: the operator has
            // something to fix either way, and reporting it as empty hides it.
            return Optional.empty();
        }
    }

    /**
     * Returns the credentials, as {@link AccountContext#readableCredentials()} does.
     *
     * @return The entries, possibly empty, or empty when the vault is locked or unreadable.
     */
    public Optional<Map<String, VaultEntry>> credentials() {
        // A task's own tokens are not credentials: no listing and no choice may see them.
        return readable().map(CredentialSecrets::readable);
    }

    /**
     * Returns the grants people have given, keyed by the entry they were given for.
     *
     * @return The grants, or empty when the vault is locked or unreadable.
     */
    public Optional<Map<String, VaultEntry>> grants() {
        return readable()
                .map(
                        all -> {
                            final Map<String, VaultEntry> grants = new LinkedHashMap<>();
                            all.forEach(
                                    (name, entry) -> {
                                        if (name.startsWith(VaultNames.GRANT_PREFIX)) {
                                            grants.put(
                                                    name.substring(
                                                            VaultNames.GRANT_PREFIX.length()),
                                                    entry);
                                        }
                                    });
                            return grants;
                        });
    }

    /**
     * Says whether the vault holds an entry, without giving it out.
     *
     * @param name The entry's name.
     * @return Whether it does; {@code false} for a shut vault.
     * @throws VaultException If the vault is open and cannot be read.
     */
    public boolean holds(final String name) {
        return opening().map(way -> read(way).containsKey(name)).orElse(false);
    }
}
