package org.fuin.porelo.app.base;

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
 * What one process knows about opening its vaults: the passphrases a person typed, and what runs at
 * an opening and whether it ran.
 *
 * <p>A command or the daemon makes one with its context, and every copy of that context hands it
 * on, so a passphrase is asked once per process and vault file. Two sessions share nothing, so two
 * contexts built apart never see what the other was told.
 */
public final class VaultSession {

    /** How long a failed run of the hook waits before this session runs it again. */
    private static final Duration RETRY_EVERY = Duration.ofMinutes(1);

    /** What runs at an opening, or {@code null} for nothing. */
    private final PoreloContext.@Nullable OpenedVault hook;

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

    /** Creates a session that runs nothing at an opening. */
    public VaultSession() {
        this(null, RETRY_EVERY, System::nanoTime);
    }

    /**
     * Creates a session.
     *
     * @param hook What runs when a vault is opened, or {@code null} for nothing.
     * @param retryEvery How long a failed run waits before it is run again.
     * @param nanos A monotonic clock in nanoseconds, {@code System::nanoTime} outside a test.
     */
    public VaultSession(
            final PoreloContext.@Nullable OpenedVault hook,
            final Duration retryEvery,
            final LongSupplier nanos) {
        this.hook = hook;
        this.retryNanos = retryEvery.toNanos();
        this.nanos = nanos;
    }

    /**
     * Creates a session that runs the given hook at an opening, a failed run again after a minute.
     *
     * @param hook What runs when a vault is opened.
     * @return The session.
     */
    public static VaultSession opening(final PoreloContext.OpenedVault hook) {
        return new VaultSession(hook, RETRY_EVERY, System::nanoTime);
    }

    /**
     * Returns a context as the given one, but holding this session in place of its own: for a test
     * that gives its context a hook, a retry period or a clock.
     *
     * @param like The context to take every other part from.
     * @return The context, sharing nothing about opening with the one given.
     */
    public PoreloContext heldBy(final PoreloContext like) {
        return new PoreloContext(
                        like.runner(),
                        like.paths(),
                        like.exec(),
                        like.environment(),
                        like.recognizesTasks(),
                        like.prompt(),
                        like.input(),
                        like.machineName(),
                        like.hostVault(),
                        like.accountSettings(),
                        this,
                        like.runtimes(),
                        like.enforcements())
                .withProjectReader(like.projectReader());
    }

    /** Returns what runs at an opening, or {@code null} for nothing. */
    PoreloContext.@Nullable OpenedVault hook() {
        return hook;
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
