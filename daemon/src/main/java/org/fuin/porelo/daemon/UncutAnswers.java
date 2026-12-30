package org.fuin.porelo.daemon;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.http.Answers;

/**
 * Sends a call's answers on a thread of their own, so a stop that interrupts the call's thread
 * leaves the caller's connection open: a channel is closed by an interrupt of the thread that uses
 * it, and the last answer, which says that the start was stopped, could then not be sent.
 *
 * @param <A> The answer.
 */
final class UncutAnswers<A extends WireRecord> implements Answers<A>, AutoCloseable {

    /** How long a caller that reads nothing may hold up a call that was interrupted. */
    static final Duration UNREAD = Duration.ofSeconds(5);

    private final Answers<? super A> answers;

    private final Duration unread;

    /**
     * Whether the call was interrupted once: its cleanup clears the thread's own mark, and every
     * later answer is still limited. Each has the whole time, as the cleanup may take longer.
     */
    private volatile boolean stopped;

    private final ExecutorService sending =
            Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon(true).name("answers").factory());

    /**
     * Constructor.
     *
     * @param answers Where the answers go.
     * @param unread How long a caller that reads nothing may hold up a call that was interrupted.
     */
    UncutAnswers(final Answers<? super A> answers, final Duration unread) {
        this.answers = answers;
        this.unread = unread;
    }

    /** {@inheritDoc} */
    @Override
    public boolean streaming() {
        return answers.streaming();
    }

    /** {@inheritDoc} */
    @Override
    public void more(final A answer) throws IOException {
        apart(
                () -> {
                    answers.more(answer);
                    return true;
                });
    }

    /** {@inheritDoc} */
    @Override
    public void last(final A answer) throws IOException {
        apart(
                () -> {
                    answers.last(answer);
                    return true;
                });
    }

    /** {@inheritDoc} */
    @Override
    public boolean open() {
        try {
            return apart(answers::open);
        } catch (final IOException ex) {
            return false;
        }
    }

    /** Ends the thread; every answer was sent or given up before. */
    @Override
    public void close() {
        sending.shutdownNow();
    }

    private boolean apart(final Callable<Boolean> work) throws IOException {
        final Future<Boolean> sent;
        try {
            sent = sending.submit(work);
        } catch (final RejectedExecutionException ex) {
            throw new IOException("the call is over", ex);
        }
        boolean interrupted = Thread.interrupted();
        if (interrupted) {
            stopped = true;
        }
        long deadline = System.nanoTime() + unread.toNanos();
        try {
            while (true) {
                try {
                    return stopped
                            ? sent.get(
                                    Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)
                            : sent.get();
                } catch (final InterruptedException ex) {
                    interrupted = true;
                    if (!stopped) {
                        stopped = true;
                        deadline = System.nanoTime() + unread.toNanos();
                    }
                }
            }
        } catch (final TimeoutException ex) {
            // Closes the connection, as nobody reads from it.
            sent.cancel(true);
            throw new IOException("the caller does not read its answers", ex);
        } catch (final ExecutionException ex) {
            switch (ex.getCause()) {
                case final IOException gone -> throw gone;
                case final RuntimeException wrong -> throw wrong;
                case final Error broken -> throw broken;
                case null, default -> throw new IOException(ex);
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
