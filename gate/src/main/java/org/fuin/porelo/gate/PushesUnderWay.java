package org.fuin.porelo.gate;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Objects;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * Tells another process that a task's gate is taking a push, from the request's first byte to its
 * answer, and lets that process keep the gate from taking one: the gate and the daemon that ends
 * the task are two processes, and a push has no ref while it is received.
 *
 * <p>A file beside the mirror's refs, locked and never written: a process that ends gives it up.
 */
public final class PushesUnderWay {

    /** How often a lock the other side holds is asked for again. */
    private static final Duration LOOK = Duration.ofMillis(20);

    /** What runs while no push is taken. */
    @FunctionalInterface
    public interface Work {

        /**
         * Runs it.
         *
         * @throws IOException When it fails.
         */
        void run() throws IOException;
    }

    private final @Nullable Path lock;

    private int pushes;

    private @Nullable FileChannel held;

    /**
     * Constructor for the gate's side.
     *
     * @param mirror The bare mirror.
     * @param ref The task's incoming ref; any other, and {@code null}, tells nobody.
     */
    PushesUnderWay(final Path mirror, final @Nullable String ref) {
        this.lock =
                ref == null || !ref.startsWith(GitGate.INCOMING)
                        ? null
                        : lockOf(Objects.requireNonNull(mirror, "mirror"), ref);
    }

    private static Path lockOf(final Path mirror, final String ref) {
        return mirror.resolve("porelo-pushes")
                .resolve(ref.substring(GitGate.INCOMING.length()) + ".lock");
    }

    /**
     * Begins a push.
     *
     * @param wait The longest it waits for whoever keeps the gate from taking one.
     * @return Whether it may go on; {@link #left} follows then.
     * @throws IOException When the lock cannot be made or asked for, or the wait is interrupted.
     */
    synchronized boolean entered(final Duration wait) throws IOException {
        if (lock == null) {
            return true;
        }
        if (pushes == 0) {
            final FileChannel channel = open(lock);
            boolean locked = false;
            try {
                final long until = System.nanoTime() + wait.toNanos();
                while (!(locked = taken(channel)) && System.nanoTime() < until) {
                    Thread.sleep(LOOK);
                }
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted while waiting to take a push", ex);
            } finally {
                if (!locked) {
                    channel.close();
                }
            }
            if (!locked) {
                return false;
            }
            held = channel;
        }
        pushes++;
        return true;
    }

    /**
     * Ends a push {@link #entered} let on.
     *
     * @throws IOException When the lock cannot be given up.
     */
    synchronized void left() throws IOException {
        if (lock == null || --pushes > 0) {
            return;
        }
        final FileChannel channel = Objects.requireNonNull(held, "a push holds the lock");
        held = null;
        // Closing gives the lock up.
        channel.close();
    }

    /**
     * Runs something while a task's gate takes no push, or nothing when it takes one now.
     *
     * @param mirror The bare mirror, which is there.
     * @param ref The task's incoming ref.
     * @param work What runs; a push that comes meanwhile waits for it.
     * @return Whether it ran.
     * @throws IOException When the lock cannot be made or asked for, or the work fails.
     */
    public static boolean whileNone(final Path mirror, final String ref, final Work work)
            throws IOException {
        try (FileChannel channel = open(lockOf(mirror, ref))) {
            if (!taken(channel)) {
                return false;
            }
            work.run();
            return true;
        }
    }

    private static FileChannel open(final Path lock) throws IOException {
        Directories.create(lock.getParent());
        return FileChannel.open(
                lock,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }

    private static boolean taken(final FileChannel channel) throws IOException {
        try {
            final FileLock lock = channel.tryLock();
            return lock != null;
        } catch (final OverlappingFileLockException ex) {
            // Held in this very process.
            return false;
        }
    }
}
