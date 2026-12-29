package org.fuin.porelo.app.taskstate;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.LimitFactors;

/**
 * The open view of a task's virtual screen, as everyone but its command sees it.
 *
 * <p>The command holds a lock in the task's state directory for as long as the view is open, and
 * records its process right after it took it. The lock is what says that a view is open: the kernel
 * gives it back however the command ended, while a record outlives a killed one.
 */
public final class OpenView {

    /** How long closing a view may take in all, before the machine's limit factor. */
    static final Duration LIMIT = Duration.ofSeconds(10);

    private static final Duration LOOK = Duration.ofMillis(50);

    /** What became of a view that was to be closed. */
    public enum Closed {
        /** None was open. */
        NONE_OPEN,

        /** It was open and is closed. */
        CLOSED,

        /** It did not end within the limit, and may still be open. */
        NOT_CLOSED
    }

    private OpenView() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the lock a view's command holds.
     *
     * @param state The task's state directory.
     * @return The lock file.
     */
    public static Path lockFile(final Path state) {
        return state.resolve("view.lock");
    }

    /**
     * Returns the record of the process of a view's command.
     *
     * @param state The task's state directory.
     * @return The pid file.
     */
    public static Path record(final Path state) {
        return state.resolve("view.pid");
    }

    /**
     * Says whether a view of a task is open now, whoever opened it.
     *
     * @param state The task's state directory.
     * @return Whether its lock is held; one that cannot be asked counts as held.
     */
    public static boolean isOpen(final Path state) {
        return FileLocks.inUse(lockFile(state));
    }

    /**
     * Ends the open view of a task and waits until it is gone.
     *
     * <p>A view just opened holds its lock before its process is recorded, so the record is waited
     * for within the same limit.
     *
     * @param state The task's state directory.
     * @param limits The factors the limit and the looks follow.
     * @return What became of it.
     */
    public static Closed close(final Path state, final LimitFactors limits) {
        return close(state, limits.machines(LIMIT), limits);
    }

    static Closed close(final Path state, final Duration limit, final LimitFactors limits) {
        if (!isOpen(state)) {
            return Closed.NONE_OPEN;
        }
        final long until = System.nanoTime() + limit.toNanos();
        while (true) {
            final long left = until - System.nanoTime();
            final Optional<ProcessHandle> holder = HelperPid.verified(record(state));
            if (holder.isPresent() && left > 0) {
                final Duration grace = limits.machines(HelperPid.GRACE);
                final Duration rest = Duration.ofNanos(left);
                HelperPid.endAll(
                        List.of(holder.get()), rest.compareTo(grace) < 0 ? rest : grace, limits);
            }
            if (!isOpen(state)) {
                return Closed.CLOSED;
            }
            if (left <= 0) {
                return Closed.NOT_CLOSED;
            }
            try {
                Thread.sleep(limits.polling(LOOK));
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                return Closed.NOT_CLOSED;
            }
        }
    }

    /** What runs while a view is open. */
    @FunctionalInterface
    public interface Held {

        /**
         * Runs.
         *
         * @return The command's exit code.
         * @throws IOException Reading or writing failed.
         */
        int run() throws IOException;
    }

    /**
     * Runs something as the one open view of a task, this process recorded as its command.
     *
     * @param state The task's state directory, which exists.
     * @param limits The factors a wait for a mere question follows.
     * @param held What runs while the view is open.
     * @return Its answer, or empty when a view is open already.
     * @throws IOException The lock cannot be taken, or what ran failed.
     */
    public static Optional<Integer> holding(
            final Path state, final LimitFactors limits, final Held held) throws IOException {
        return FileLocks.holdingIfFree(
                lockFile(state),
                limits,
                () -> {
                    HelperPid.record(record(state));
                    return held.run();
                });
    }
}
