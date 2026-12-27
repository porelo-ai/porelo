package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * The one wait for a helper of a task that was just begun: as long as it runs, up to the patience,
 * and no longer than it runs.
 *
 * <p>A slow machine may need far longer than a fast one until a helper is there, and one that ended
 * never will be: only its process tells the two apart, so what is said of a failure says which it
 * was.
 */
final class HelperWait {

    /** How long a helper that still runs is waited for, under the {@code machines} factor. */
    static final Duration PATIENCE = Duration.ofSeconds(120);

    /**
     * How long, where others wait behind it: a call to the daemon, whose caller gives up after 30
     * seconds, and the daemon's look at every task.
     */
    static final Duration HELD_UP = Duration.ofSeconds(20);

    /** How often it is looked at, under the {@code polling} factor. */
    static final Duration LOOK = Duration.ofMillis(100);

    private final Process helper;

    private final LimitFactors limits;

    private final Duration patience;

    private final long begun = System.nanoTime();

    /**
     * Constructor for a helper begun right now.
     *
     * @param helper The helper's process.
     * @param limits The account's time factors.
     */
    HelperWait(final Process helper, final LimitFactors limits) {
        this(helper, limits, PATIENCE);
    }

    /**
     * Constructor for a helper begun right now that is waited for otherwise than in a start.
     *
     * @param helper The helper's process.
     * @param limits The account's time factors.
     * @param patience How long it is waited for, under the {@code machines} factor.
     */
    HelperWait(final Process helper, final LimitFactors limits, final Duration patience) {
        this.helper = helper;
        this.limits = limits;
        this.patience = patience;
    }

    /**
     * Returns the helper's process.
     *
     * @return The process.
     */
    Process helper() {
        return helper;
    }

    /**
     * Waits until something the helper brings about is there. The patience runs from the helper's
     * begin, across every wait for it.
     *
     * @param there Whether it is there.
     * @return Whether it came, before the helper ended or the patience ran out.
     */
    boolean until(final BooleanSupplier there) {
        final long most = limits.machines(patience).toNanos();
        final Duration look = limits.polling(LOOK);
        while (true) {
            // Asked first: one that ended may have brought it about right before.
            final boolean runs = helper.isAlive();
            if (there.getAsBoolean()) {
                return true;
            }
            if (!runs || System.nanoTime() - begun >= most) {
                return false;
            }
            try {
                Thread.sleep(look);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    /**
     * Waits until the helper has recorded itself: before that, nothing that cleans up finds it.
     *
     * @param pid The record it writes.
     * @return Whether it did, and still runs.
     */
    boolean recorded(final Path pid) {
        // A record an earlier one left may still name a running process.
        return until(() -> HelperPid.verified(pid).isPresent() && helper.isAlive());
    }

    /**
     * Waits until the helper has written a token.
     *
     * @param file The file it writes the token to.
     * @return The token, or {@code null} when none came.
     */
    @Nullable String token(final Path file) {
        return until(() -> written(file) != null) ? written(file) : null;
    }

    /**
     * Returns a token that was written, without waiting.
     *
     * @param file The token's file.
     * @return The token, or {@code null} while there is none.
     */
    static @Nullable String written(final Path file) {
        try {
            final String token = Files.readString(file, StandardCharsets.UTF_8).strip();
            return token.isEmpty() ? null : token;
        } catch (final IOException ex) {
            return null;
        }
    }

    /**
     * Returns a message with why the helper is not there. Asked before it is ended by whoever
     * waited, since its exit code would say nothing after.
     *
     * @param what What failed.
     * @return The message.
     */
    String failed(final String what) {
        if (helper.isAlive()) {
            return what
                    + ": it still ran after "
                    + Duration.ofNanos(System.nanoTime() - begun).toSeconds()
                    + " seconds; on a slow machine set 'limits.machines' higher";
        }
        return what + ": it ended with exit code " + helper.exitValue();
    }
}
