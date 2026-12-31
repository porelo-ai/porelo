package org.fuin.porelo.app.account;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Collections;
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

    /** What the check running now read of the vault. */
    private static final ScopedValue<Held> CHECK = ScopedValue.newInstance();

    /** What one check holds, the file as it was when it was read, and what opened it. */
    private static final class Held {
        /** Keys the digests of this check, so none of them means anything outside it. */
        private final byte[] key = new byte[32];

        private @Nullable FileState file;
        private byte[] opener = new byte[0];
        private Map<String, VaultEntry> entries = Map.of();

        Held() {
            new SecureRandom().nextBytes(key);
        }

        void drop() {
            file = null;
            opener = new byte[0];
            entries = Map.of();
        }
    }

    /** What tells one state of a vault file from another. */
    private record FileState(Path path, FileTime modified, long size, @Nullable Object fileKey) {

        static @Nullable FileState of(final VaultFile vault) {
            try {
                final BasicFileAttributes now =
                        Files.readAttributes(vault.path(), BasicFileAttributes.class);
                return new FileState(
                        vault.path().toAbsolutePath(),
                        now.lastModifiedTime(),
                        now.size(),
                        now.fileKey());
            } catch (final IOException ex) {
                return null;
            }
        }
    }

    /**
     * Runs one check that asks the vault through several callers: what the first of them decrypted
     * answers the others on this thread, until the file or what opens it changes or {@link #again}
     * is called.
     *
     * @param <T> What the check answers.
     * @param <E> What it throws.
     * @param check The check.
     * @return Its answer.
     * @throws E As the check does.
     */
    public static <T, E extends Throwable> T once(final ScopedValue.CallableOp<T, E> check)
            throws E {
        return CHECK.isBound() ? check.call() : ScopedValue.where(CHECK, new Held()).call(check);
    }

    /** Lets the check running now, if any, read the vault anew at its next question. */
    public static void again() {
        if (CHECK.isBound()) {
            final Held held = CHECK.get();
            synchronized (held) {
                held.drop();
            }
        }
    }

    /**
     * Returns everything the vault holds, decrypted once for the check running now, if any.
     *
     * @param vault The vault.
     * @param opener What opens it, asked for now, so that a shut vault never gets this far.
     * @return The entries, which nobody changes.
     * @throws VaultException If it cannot be read.
     */
    public static Map<String, VaultEntry> entries(
            final VaultFile vault, final VaultFile.Opener opener) {
        if (!CHECK.isBound()) {
            return vault.read(opener);
        }
        final Held held = CHECK.get();
        synchronized (held) {
            // From before the read: a file changed during it is read again next time.
            final FileState now = FileState.of(vault);
            final byte[] asking;
            try {
                asking = opener.digest(held.key);
            } catch (final VaultException ex) {
                held.drop();
                throw ex;
            }
            // Only what opened the vault is answered from what it holds: another opener has to
            // open it.
            if (now == null
                    || !now.equals(held.file)
                    || !MessageDigest.isEqual(asking, held.opener)) {
                held.drop();
                held.entries = Collections.unmodifiableMap(vault.read(opener));
                held.opener = asking;
                held.file = now;
            }
            return held.entries;
        }
    }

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
                held = entries(vault, way);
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
