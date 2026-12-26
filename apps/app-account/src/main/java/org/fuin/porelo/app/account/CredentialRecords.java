package org.fuin.porelo.app.account;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.process.ToTheEnd;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * Writes the credential records and the vault entries they describe, under one lock for every
 * process.
 */
public final class CredentialRecords {
    private static final ConcurrentHashMap<Path, ReentrantLock> LOCKS = new ConcurrentHashMap<>();

    private final AccountContext context;
    private final Consumer<Step> steps;

    /**
     * Constructor.
     *
     * @param context The machine.
     */
    public CredentialRecords(final AccountContext context) {
        this(context, step -> {});
    }

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param steps Runs at each {@link Step} of a write.
     */
    public CredentialRecords(final AccountContext context, final Consumer<Step> steps) {
        this.context = context;
        this.steps = steps;
    }

    /** A point in a write of a credential's secret and its record, where a test makes one fail. */
    public enum Step {
        /** Inside the vault update, the vault read and not yet written. */
        VAULT_HELD,
        /** The vault update returned and the registry is not yet written. */
        VAULT_WRITTEN
    }

    /** Runs what stands at a step. */
    public void step(final Step step) {
        steps.accept(step);
    }

    /** Something that runs under the registry's locks and may fail on a file. */
    @FunctionalInterface
    public interface Locked<T> {
        /** Runs it. */
        T run() throws IOException;
    }

    /** Something that runs under the registry's locks, answering nothing. */
    @FunctionalInterface
    public interface Doing {
        /** Runs it. */
        void run() throws IOException;
    }

    /** Runs a change that answers nothing, as {@link #underRegistryLock}. */
    public void underRegistryLockDoing(Doing body) throws IOException {
        underRegistryLock(
                () -> {
                    body.run();
                    return Boolean.TRUE;
                });
    }

    /**
     * Runs a change that answers nothing, as {@link #underRegistryLock}, to its end although the
     * thread that asks is interrupted: the vault and the records it writes belong together. A
     * thread that holds the lock already runs it itself, since any other would wait for it for
     * ever.
     */
    public void toTheEndUnderRegistryLock(Doing body) throws IOException {
        final Path file = context.paths().vault().credentialRegistry().toAbsolutePath();
        if (LOCKS.computeIfAbsent(file, any -> new ReentrantLock()).isHeldByCurrentThread()) {
            // Held already, so only this thread gets past it.
            body.run();
            return;
        }
        ToTheEnd.of(
                IOException.class,
                () -> {
                    underRegistryLockDoing(body);
                    return Boolean.TRUE;
                });
    }

    /**
     * Runs a change of the records and of the vault under the registry's lock, for this process's
     * threads and, through a file beside the registry, for every other process.
     */
    public <T> T underRegistryLock(Locked<T> body) throws IOException {
        final Path file = context.paths().vault().credentialRegistry().toAbsolutePath();
        final ReentrantLock lock = LOCKS.computeIfAbsent(file, any -> new ReentrantLock());
        if (lock.isHeldByCurrentThread()) {
            // A file lock does not nest.
            return body.run();
        }
        lock.lock();
        try {
            Directories.create(file.getParent());
            try (FileChannel channel =
                            FileChannel.open(
                                    file.resolveSibling(file.getFileName() + ".lock"),
                                    StandardOpenOption.CREATE,
                                    StandardOpenOption.WRITE);
                    var ignored = channel.lock()) {
                return body.run();
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Binds a secret in the vault, then writes the records that describe it, so that a record never
     * describes a secret the vault did not get.
     *
     * <p>The caller holds the registry lock; the vault update runs under the vault's own lock and
     * the registry write after it returns, so the two are two writes with a gap between them. A
     * vault update that fails leaves the records as they were. A registry write that fails puts
     * back, in a second vault update, the entry the first one replaced, or removes the one it
     * added, but only while the entry there is still the one this call wrote: one another writer
     * changed meanwhile is left, and the failure says so. A crash in the gap leaves the new secret
     * beside the old record, which withholds it until it is stored again.
     *
     * @param opener What opens the vault.
     * @param name The vault entry's name.
     * @param still Whether the entry held is still the one this write replaces; when it is not,
     *     nothing is written.
     * @param entry The entry to bind.
     * @param next The records to write once the vault holds the entry.
     * @return Whether the entry was bound and the records written.
     * @throws IOException When the registry cannot be written, with a failed restore added to it.
     */
    public boolean bindThenRecord(
            final VaultFile.Opener opener,
            final String name,
            final Predicate<@Nullable VaultEntry> still,
            final VaultEntry entry,
            final List<Credential> next)
            throws IOException {
        // Taken inside the update, so it is what this write replaced, not what an earlier read saw.
        final AtomicReference<VaultEntry> kept = new AtomicReference<>();
        final AtomicBoolean bound = new AtomicBoolean();
        context.vault()
                .update(
                        opener,
                        entries -> {
                            step(Step.VAULT_HELD);
                            final VaultEntry held = entries.get(name);
                            if (!still.test(held)) return entries;
                            kept.set(held);
                            entries.put(name, entry);
                            bound.set(true);
                            return entries;
                        });
        if (!bound.get()) return false;
        step(Step.VAULT_WRITTEN);
        try {
            write(next);
        } catch (IOException | RuntimeException ex) {
            restore(opener, name, entry, kept.get(), ex);
            throw ex;
        }
        return true;
    }

    /**
     * Puts back the entry a write replaced, or removes the one it added, while the entry there is
     * still the one it wrote, and leaves one already as it was before the write; adds to the
     * failure a restore that fails or an entry left as another writer changed it.
     */
    private void restore(
            final VaultFile.Opener opener,
            final String name,
            final VaultEntry written,
            final @Nullable VaultEntry kept,
            final Exception failure) {
        final AtomicBoolean left = new AtomicBoolean();
        try {
            context.vault()
                    .update(
                            opener,
                            entries -> {
                                final VaultEntry there = entries.get(name);
                                // Already as it was before this write: nothing to put back.
                                if (kept == null
                                        ? there == null
                                        : there != null && there.sameAs(kept)) return entries;
                                if (there == null || !there.sameAs(written)) {
                                    left.set(true);
                                } else if (kept == null) {
                                    entries.remove(name);
                                } else {
                                    entries.put(name, kept);
                                }
                                return entries;
                            });
        } catch (RuntimeException failed) {
            failure.addSuppressed(failed);
            return;
        }
        if (left.get())
            failure.addSuppressed(
                    new CredentialException(
                            "the vault entry '"
                                    + name
                                    + "' changed after this write and is left as it is"));
    }

    /** The secret a bound entry holds, in the form it was bound in. */
    public static Object secretOf(VaultEntry held) {
        return "parts".equals(held.settings().get("secret_form"))
                ? Objects.requireNonNull(Json.parseExact(held.value()))
                : held.value();
    }

    /** Returns the file the records are in. */
    public Path registryFile() {
        return context.paths().vault().credentialRegistry().toAbsolutePath();
    }

    /**
     * Writes the records in one move; the caller holds the registry lock.
     *
     * @param records All records.
     * @throws IOException When they cannot be written.
     */
    public void write(List<Credential> records) throws IOException {
        final Path file = context.paths().vault().credentialRegistry();
        Directories.create(file.getParent());
        final Path pending = Files.createTempFile(file.getParent(), "credentials-", ".pending");
        try {
            // JSON is a YAML subset and gives every scalar one escaping and canonical
            // representation.
            Files.writeString(
                    pending,
                    Json.write(
                                    Map.of(
                                            "credentials",
                                            records.stream().map(Credential::asMap).toList()))
                            + "\n");
            Files.move(
                    pending,
                    file,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pending);
        }
    }
}
