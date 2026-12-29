package org.fuin.porelo.app.account;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.HostSystem;
import org.fuin.porelo.wire.LimitFactors;

/**
 * Holds a file's lock across threads and processes: the daemon's pass and a command at the terminal
 * work on one mailbox, and a lock of either kind alone leaves the other way open.
 */
public final class FileLocks {

    /**
     * One lock per file in this process: a second channel's lock of the same file throws instead of
     * waiting.
     */
    private static final ConcurrentHashMap<Path, ReentrantLock> HELD = new ConcurrentHashMap<>();

    private FileLocks() {}

    /** What runs while the lock is held. */
    @FunctionalInterface
    public interface Locked<T> {

        /**
         * Runs.
         *
         * @return Its answer.
         * @throws IOException Reading or writing failed.
         */
        T run() throws IOException;
    }

    /**
     * Runs something while holding the lock on a file, made if it is not there.
     *
     * @param <T> What it answers.
     * @param lock The lock file.
     * @param locked What runs.
     * @return Its answer.
     * @throws IOException Locking, reading or writing failed.
     */
    public static <T> T holding(final Path lock, final Locked<T> locked) throws IOException {
        return holding(lock, locked, true);
    }

    /**
     * Runs something while holding the lock on a file in a directory that must exist: the lock file
     * is made if it is not there, its directory never.
     *
     * <p>For a lock inside a task's mailbox. Making the lock's parents made a removed task's
     * mailbox again when its removal came between a writer's check and its lock, and the task's
     * retired name stayed taken while the mailbox was there.
     *
     * @param <T> What it answers.
     * @param lock The lock file.
     * @param locked What runs.
     * @return Its answer.
     * @throws NoSuchFileException The lock's directory is gone.
     * @throws IOException Locking, reading or writing failed.
     */
    public static <T> T holdingInside(final Path lock, final Locked<T> locked) throws IOException {
        return holding(lock, locked, false);
    }

    private static <T> T holding(final Path lock, final Locked<T> locked, final boolean parents)
            throws IOException {
        final ReentrantLock here =
                HELD.computeIfAbsent(
                        lock.toAbsolutePath().normalize(), path -> new ReentrantLock());
        here.lock();
        try {
            if (here.getHoldCount() > 1) {
                return locked.run();
            }
            if (parents) {
                Directories.create(lock.toAbsolutePath().getParent());
            }
            while (true) {
                final Object before;
                try {
                    before = fileKey(lock);
                } catch (NoSuchFileException ex) {
                    try {
                        // Fails with NoSuchFileException once its directory is gone.
                        Files.createFile(lock);
                    } catch (FileAlreadyExistsException createdMeanwhile) {
                        // Another process made it; read its identity on the next pass.
                    }
                    continue;
                }
                final FileChannel channel;
                try {
                    channel =
                            FileChannel.open(
                                    lock, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                } catch (NoSuchFileException ex) {
                    continue;
                }
                try (channel;
                        FileLock held = channel.lock(from(), Long.MAX_VALUE - from(), false)) {
                    final Object after;
                    try {
                        after = lockedKey(lock, channel);
                    } catch (NoSuchFileException ex) {
                        continue;
                    }
                    if (before.equals(after)) {
                        return locked.run();
                    }
                    // A holder removed it while this process waited on the old inode.
                }
            }
        } finally {
            here.unlock();
        }
    }

    /**
     * Runs something while holding the lock on a file, made if it is not there, only when nobody
     * holds it now: a second sign-in of one agent says the first runs instead of queueing behind
     * it.
     *
     * @param <T> What it answers.
     * @param lock The lock file.
     * @param limits The factors the wait for a probe and the looks at the lock follow.
     * @param locked What runs.
     * @return Its answer, or empty when the lock is held - by another process, another thread, or
     *     this thread already.
     * @throws IOException Locking, reading or writing failed.
     */
    public static <T> java.util.Optional<T> holdingIfFree(
            final Path lock, final LimitFactors limits, final Locked<T> locked) throws IOException {
        // A probe holds it for a moment; a sign-in for minutes.
        return holdingWithin(lock, limits.machines(PROBE), limits, locked);
    }

    /**
     * Runs something while holding the lock on a file, made if it is not there, when it comes free
     * within the wait given: what runs under it has a bound of its own, which a wait without one
     * would take away.
     *
     * @param <T> What it answers.
     * @param lock The lock file.
     * @param wait How long it may take to come free, in this process and in others together.
     * @param limits The factors how often the lock is looked at follows.
     * @param locked What runs.
     * @return Its answer, or empty when the lock did not come free within the wait - or this thread
     *     holds it already.
     * @throws IOException Locking, reading or writing failed.
     */
    public static <T> java.util.Optional<T> holdingWithin(
            final Path lock,
            final java.time.Duration wait,
            final LimitFactors limits,
            final Locked<T> locked)
            throws IOException {
        final long until = System.nanoTime() + wait.toNanos();
        final java.time.Duration look = limits.polling(LOOK);
        final ReentrantLock here =
                HELD.computeIfAbsent(
                        lock.toAbsolutePath().normalize(), path -> new ReentrantLock());
        try {
            if (!here.tryLock(wait.toNanos(), java.util.concurrent.TimeUnit.NANOSECONDS)) {
                return java.util.Optional.empty();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return java.util.Optional.empty();
        }
        try {
            if (here.getHoldCount() > 1) {
                return java.util.Optional.empty();
            }
            Directories.create(lock.toAbsolutePath().getParent());
            while (true) {
                final Object before;
                try {
                    before = fileKey(lock);
                } catch (NoSuchFileException ex) {
                    try {
                        Files.createFile(lock);
                    } catch (FileAlreadyExistsException createdMeanwhile) {
                        // Another process made it; read its identity on the next pass.
                    }
                    continue;
                }
                final FileChannel channel;
                try {
                    channel =
                            FileChannel.open(
                                    lock, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                } catch (NoSuchFileException ex) {
                    continue;
                }
                try (channel) {
                    final FileLock held;
                    try {
                        held = tryLockUntil(channel, until, look);
                    } catch (java.nio.channels.OverlappingFileLockException ex) {
                        return java.util.Optional.empty();
                    }
                    if (held == null) {
                        return java.util.Optional.empty();
                    }
                    try (held) {
                        final Object after;
                        try {
                            after = lockedKey(lock, channel);
                        } catch (NoSuchFileException ex) {
                            continue;
                        }
                        if (before.equals(after)) {
                            return java.util.Optional.of(locked.run());
                        }
                    }
                }
            }
        } finally {
            here.unlock();
        }
    }

    /** How long a lock held by another process's probe may take to come free. */
    private static final java.time.Duration PROBE = java.time.Duration.ofSeconds(1);

    /** How often a file lock another process holds is tried again while it is waited for. */
    private static final java.time.Duration LOOK = java.time.Duration.ofMillis(20);

    /**
     * Takes a file lock, trying again until the deadline: another process's probe holds it briefly,
     * and another push for as long as its forge takes.
     */
    private static @org.jspecify.annotations.Nullable FileLock tryLockUntil(
            final FileChannel channel, final long until, final java.time.Duration look)
            throws IOException {
        while (true) {
            final FileLock taken = channel.tryLock(from(), Long.MAX_VALUE - from(), false);
            if (taken != null || System.nanoTime() - until > 0) {
                return taken;
            }
            try {
                Thread.sleep(look);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
    }

    /**
     * Says whether the calling thread holds a lock file now.
     *
     * @param lock The lock file.
     * @return Whether it does; a thread it waits for, or another process, is not it.
     */
    public static boolean heldHere(final Path lock) {
        final ReentrantLock here = HELD.get(lock.toAbsolutePath().normalize());
        return here != null && here.isHeldByCurrentThread();
    }

    private static Object fileKey(final Path lock) throws IOException {
        return fileKey(lock, HostSystem.current());
    }

    /** What the file at a path is, once it is locked through a channel. */
    private static Object lockedKey(final Path lock, final FileChannel channel) throws IOException {
        return lockedKey(lock, channel, HostSystem.current());
    }

    /**
     * Windows tells no identity of a file, so there the holder writes a word of its own through the
     * locked channel and reads it back at the path: a file put in the lock's place holds another.
     */
    static Object lockedKey(final Path lock, final FileChannel channel, final HostSystem system)
            throws IOException {
        if (system != HostSystem.WINDOWS) {
            return fileKey(lock, system);
        }
        final byte[] word =
                java.util
                        .UUID
                        .randomUUID()
                        .toString()
                        .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        channel.truncate(0);
        channel.write(java.nio.ByteBuffer.wrap(word), 0);
        return java.util.Arrays.equals(word, Files.readAllBytes(lock)) ? THERE : "another file";
    }

    /** What stands for a file's identity on Windows before it is locked: that it is there. */
    private static final Object THERE = "there";

    /**
     * What is locked: the whole file, on Windows its last byte alone, since nobody could read a
     * locked part there, not even its holder by the path.
     */
    private static long from() {
        return HostSystem.current() == HostSystem.WINDOWS ? Long.MAX_VALUE - 1 : 0;
    }

    static Object fileKey(final Path lock, final HostSystem system) throws IOException {
        if (system == HostSystem.WINDOWS) {
            if (!Files.readAttributes(lock, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                    .isRegularFile()) {
                throw new IOException(lock + " is no regular file");
            }
            return THERE;
        }
        return java.util.Objects.requireNonNull(
                Files.readAttributes(lock, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                        .fileKey(),
                "the lock filesystem must provide file identities");
    }

    /**
     * Runs and removes the lock file before releasing it, including when the operation fails. Call
     * this only as the last operation of any enclosing hold on the same path.
     *
     * @param <T> What it answers.
     * @param lock The lock file.
     * @param locked What runs.
     * @return Its answer.
     * @throws IOException Locking, reading, writing or unlinking failed.
     */
    public static <T> T holdingThenRemoving(final Path lock, final Locked<T> locked)
            throws IOException {
        return holding(
                lock,
                () -> {
                    final T result;
                    try {
                        result = locked.run();
                    } catch (IOException | RuntimeException | Error ex) {
                        try {
                            Files.deleteIfExists(lock);
                        } catch (IOException cleanup) {
                            ex.addSuppressed(cleanup);
                        }
                        throw ex;
                    }
                    Files.deleteIfExists(lock);
                    return result;
                });
    }

    /**
     * Says whether somebody holds a lock file now, asked as often as one likes: two questions at
     * once never take each other for a holder, as {@link #free} does. Somebody who takes the lock
     * waits out the moment a question takes, as {@link #holdingIfFree} does.
     *
     * @param lock The lock file.
     * @return Whether it is held, or cannot be asked; {@code false} when it is not there.
     */
    public static boolean inUse(final Path lock) {
        synchronized (ASKING) {
            final ReentrantLock here =
                    HELD.computeIfAbsent(
                            lock.toAbsolutePath().normalize(), path -> new ReentrantLock());
            // Asked only under this process's own lock, as in free(): closing the file here would
            // drop the lock of a thread that took it meanwhile.
            if (here.isLocked() || !here.tryLock()) {
                return true;
            }
            try (FileChannel channel =
                            FileChannel.open(
                                    lock, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
                    FileLock taken = channel.tryLock(from(), Long.MAX_VALUE - from(), true)) {
                return taken == null;
            } catch (final NoSuchFileException ex) {
                return false;
            } catch (final java.nio.channels.OverlappingFileLockException | IOException ex) {
                return true;
            } finally {
                here.unlock();
            }
        }
    }

    /** Held while {@link #inUse} asks, since one process cannot take one file's lock twice. */
    private static final Object ASKING = new Object();

    /**
     * Says whether nobody holds a lock file now, without waiting: a lock that is held - by this
     * process or another - marks what is in use, which nothing may remove.
     *
     * @param lock The lock file.
     * @return {@code true} when it could be taken this moment, or is not there, since nobody can
     *     hold a file that does not exist; {@code false} when it is held or cannot be opened.
     */
    public static boolean free(final Path lock) {
        final ReentrantLock here =
                HELD.computeIfAbsent(
                        lock.toAbsolutePath().normalize(), path -> new ReentrantLock());
        // Probed only under this process's own lock: a probe's channel closing while another
        // thread here holds the file drops that thread's lock with it.
        if (here.isLocked() || !here.tryLock()) {
            return false;
        }
        try (FileChannel channel = FileChannel.open(lock, StandardOpenOption.WRITE);
                FileLock taken = channel.tryLock(from(), Long.MAX_VALUE - from(), false)) {
            return taken != null;
        } catch (final java.nio.channels.OverlappingFileLockException ex) {
            return false;
        } catch (final NoSuchFileException ex) {
            return true;
        } catch (final IOException ex) {
            return false;
        } finally {
            here.unlock();
        }
    }
}
