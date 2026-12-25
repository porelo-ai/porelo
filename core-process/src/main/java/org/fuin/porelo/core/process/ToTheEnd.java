package org.fuin.porelo.core.process;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import org.jspecify.annotations.Nullable;

/**
 * Does work that writes to its end although the thread that asked for it is interrupted.
 *
 * <p>An interrupt closes the file a thread writes and ends the call it waits for, so what has to be
 * written runs on a thread of its own, which nobody interrupts. The work takes every lock it needs
 * itself: one the asking thread holds is not its own.
 */
public final class ToTheEnd {

    private ToTheEnd() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * The work.
     *
     * @param <T> What it answers.
     * @param <E> What it throws.
     */
    @FunctionalInterface
    public interface Work<T extends @Nullable Object, E extends Exception> {

        /**
         * Does it.
         *
         * @return Its answer.
         * @throws E When it fails.
         */
        T run() throws E;
    }

    /**
     * Does the work and waits for its end, whatever happens meanwhile.
     *
     * @param <T> What it answers.
     * @param <E> What it throws.
     * @param thrown The one checked exception it throws.
     * @param work The work.
     * @return Its answer; an interrupt that came meanwhile stands on this thread again.
     * @throws E When the work does.
     */
    public static <T extends @Nullable Object, E extends Exception> T of(
            final Class<E> thrown, final Work<T, E> work) throws E {
        final FutureTask<T> task = new FutureTask<>(work::run);
        RunningTelemetry.carrying(Thread.ofVirtual().name("to-the-end").factory())
                .newThread(task)
                .start();
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    return task.get();
                } catch (final InterruptedException ex) {
                    interrupted = true;
                }
            }
        } catch (final ExecutionException ex) {
            final Throwable failure = ex.getCause();
            if (failure instanceof Error error) {
                throw error;
            }
            if (failure instanceof RuntimeException unchecked) {
                throw unchecked;
            }
            throw java.util.Objects.requireNonNull(thrown.cast(failure), "a failed work's");
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
