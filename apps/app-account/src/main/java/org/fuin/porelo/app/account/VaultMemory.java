package org.fuin.porelo.app.account;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/**
 * What one process remembers of opening its vaults: the passphrases a person typed, and for which
 * vault what runs at an opening has run. It does not know what that is.
 */
public final class VaultMemory {

    /** How long a failed run at an opening waits before it is run again. */
    public static final Duration RETRY_EVERY = Duration.ofMinutes(1);

    /** How long a failed run of the hook waits, in nanoseconds. */
    private final long retryNanos;

    /** A monotonic clock in nanoseconds, for the wait. */
    private final LongSupplier nanos;

    /** What a person typed, by vault file. */
    private final Map<Path, char[]> asked = new ConcurrentHashMap<>();

    /** The vault files whose hook is done while they stay open. */
    private final Set<Path> opened = ConcurrentHashMap.newKeySet();

    /** One lock per vault file, so one thread runs the hook and the others wait. */
    private final ConcurrentHashMap<Path, ReentrantLock> openingLocks = new ConcurrentHashMap<>();

    /** When the hook last failed, by vault file, on {@link #nanos}. */
    private final ConcurrentHashMap<Path, Long> tried = new ConcurrentHashMap<>();

    /** Creates a memory that lets a failed run at an opening be run again after a minute. */
    public VaultMemory() {
        this(RETRY_EVERY, System::nanoTime);
    }

    /**
     * Creates a memory.
     *
     * @param retryEvery How long a failed run waits before it is run again.
     * @param nanos A monotonic clock in nanoseconds, {@code System::nanoTime} outside a test.
     */
    public VaultMemory(final Duration retryEvery, final LongSupplier nanos) {
        this.retryNanos = retryEvery.toNanos();
        this.nanos = nanos;
    }

    /**
     * Returns a copy of what was typed for the vault file, or {@code null}.
     *
     * <p>Copied under the entry's lock, as {@link #keep} and {@link #forget} zero under it: a copy
     * taken outside could catch an array another thread has just zeroed.
     */
    char @Nullable [] asked(final Path file) {
        final char[][] copy = new char[1][];
        asked.computeIfPresent(
                file,
                (key, typed) -> {
                    copy[0] = typed.clone();
                    return typed;
                });
        return copy[0];
    }

    /** Says whether a passphrase was typed for the vault file. */
    boolean knows(final Path file) {
        return asked.containsKey(file);
    }

    /** Keeps a copy of what was typed for the vault file, zeroing what it replaces. */
    void keep(final Path file, final char[] typed) {
        final char[] kept = typed.clone();
        asked.compute(
                file,
                (key, before) -> {
                    if (before != null) {
                        Arrays.fill(before, '\0');
                    }
                    return kept;
                });
    }

    /** Forgets what was typed for the vault file, zeroing it. */
    void forget(final Path file) {
        asked.computeIfPresent(
                file,
                (key, typed) -> {
                    Arrays.fill(typed, '\0');
                    return null;
                });
    }

    /** Forgets every passphrase typed in this session, zeroing each. */
    public void forgetAll() {
        asked.keySet().forEach(this::forget);
    }

    /** Says whether the hook is done for the vault file while it stays open. */
    boolean done(final Path file) {
        return opened.contains(file);
    }

    /** Notes the vault file shut, so its next opening runs the hook anew. */
    void shut(final Path file) {
        opened.remove(file);
    }

    /** Returns the vault file's opening lock. */
    ReentrantLock lock(final Path file) {
        return openingLocks.computeIfAbsent(file, key -> new ReentrantLock());
    }

    /** Says whether a failed run for the vault file still waits. */
    boolean waiting(final Path file) {
        final Long before = tried.get(file);
        return before != null && nanos.getAsLong() - before < retryNanos;
    }

    /** Notes how a run of the hook for the vault file ended. */
    void ran(final Path file, final boolean done) {
        if (done) {
            opened.add(file);
            tried.remove(file);
        } else {
            tried.put(file, nanos.getAsLong());
        }
    }
}
