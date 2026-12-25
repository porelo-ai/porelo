package org.fuin.porelo.app;

import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.function.Supplier;
import org.fuin.porelo.core.process.RunningTelemetry;

/**
 * One piece of doctor's work on a thread of its own.
 *
 * <p>Nobody leaves it running: its result is waited for until the thread has ended, and closing it
 * without having taken the result ends it first.
 *
 * @param <T> What it finds.
 */
final class Beside<T> implements AutoCloseable {

    private final FutureTask<T> work;

    private final Thread thread;

    /**
     * Makes the work, which begins with {@link #start()}.
     *
     * @param name The thread's name.
     * @param finding Finds it.
     */
    Beside(final String name, final Supplier<T> finding) {
        work = new FutureTask<>(finding::get);
        thread = Thread.ofPlatform().name(name).unstarted(RunningTelemetry.carried(work));
    }

    /**
     * Does work that no interrupt cuts short: one of the caller is kept for after it.
     *
     * @param <T> What it finds.
     * @param name The thread's name.
     * @param finding Finds it.
     * @return The result; what the work threw is thrown here.
     */
    static <T> T whole(final String name, final Supplier<T> finding) {
        final Beside<T> work = new Beside<>(name, finding);
        work.start();
        work.ended(false);
        return work.result();
    }

    /** Begins it. */
    void start() {
        thread.start();
    }

    /**
     * Waits for the result. An interrupt of the caller is handed to the work, whose own answer to
     * it is waited for, and kept for the caller.
     *
     * @return The result; what the work threw is thrown here.
     */
    T found() {
        ended(true);
        return result();
    }

    /** Ends work whose result nobody took, and waits until it has cleaned up. */
    @Override
    public void close() {
        if (thread.isAlive()) {
            thread.interrupt();
            ended(true);
        }
    }

    private T result() {
        if (work.state() == Future.State.SUCCESS) {
            return work.resultNow();
        }
        final Throwable failure = work.exceptionNow();
        if (failure instanceof Error error) {
            throw error;
        }
        throw failure instanceof RuntimeException unchecked
                ? unchecked
                : new IllegalStateException(failure);
    }

    private void ended(final boolean handing) {
        boolean interrupted = false;
        while (true) {
            try {
                thread.join();
                break;
            } catch (final InterruptedException ex) {
                interrupted = true;
                if (handing) {
                    thread.interrupt();
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
