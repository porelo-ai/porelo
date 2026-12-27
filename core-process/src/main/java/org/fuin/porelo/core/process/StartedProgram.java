package org.fuin.porelo.core.process;

import java.io.EOFException;
import java.io.IOException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.UnaryOperator;

/** The program {@link ProcessCommandRunner} keeps open. */
final class StartedProgram implements OpenProgram {

    /** How long a program told to end, or killed, is waited for. */
    private static final Duration GRACE = Duration.ofSeconds(2);

    private static final byte[] NOTHING = {};

    private final Command command;

    private final Process process;

    private final Duration limit;

    private final ProgramSpan span;

    private final UnaryOperator<CommandResult> judging;

    private final ProcessCommandRunner.Drain errors;

    private final Thread errorThread;

    private boolean closed;

    /**
     * Constructor.
     *
     * @param command What was started.
     * @param process The program.
     * @param limit How long one answer may take.
     * @param span The program's span, closed with it.
     * @param judging Refuses a result that shows the program met a bound.
     */
    StartedProgram(
            final Command command,
            final Process process,
            final Duration limit,
            final ProgramSpan span,
            final UnaryOperator<CommandResult> judging) {
        this.command = command;
        this.process = process;
        this.limit = limit;
        this.span = span;
        this.judging = judging;
        this.errors = new ProcessCommandRunner.Drain(process.getErrorStream(), null, null);
        this.errorThread = Thread.ofVirtual().start(errors);
    }

    @Override
    public <T> T ask(final byte[] question, final Answer<T> answer) {
        if (closed) {
            throw new IllegalStateException("the program has ended");
        }
        // On a thread of its own, since a blocked read of a pipe hears no interruption.
        final FutureTask<T> asked =
                new FutureTask<>(
                        () -> {
                            write(question);
                            return answer.read(process.getInputStream());
                        });
        Thread.ofVirtual().start(asked);
        boolean answered = false;
        try {
            final T said = asked.get(limit.toMillis(), TimeUnit.MILLISECONDS);
            answered = true;
            return said;
        } catch (final TimeoutException ex) {
            throw timedOut();
        } catch (final InterruptedException ex) {
            throw cancelled();
        } catch (final ExecutionException ex) {
            throw refused(Objects.requireNonNullElse(ex.getCause(), ex));
        } finally {
            if (!answered) {
                end();
            }
        }
    }

    /** Writes a question; a program that no longer takes one has ended, or is about to. */
    private void write(final byte[] question) throws EOFException {
        if (question.length == 0) {
            return;
        }
        try {
            process.getOutputStream().write(question);
            process.getOutputStream().flush();
        } catch (final IOException ex) {
            final EOFException ended = new EOFException("the program takes no more questions");
            ended.initCause(ex);
            throw ended;
        }
    }

    private CommandException timedOut() {
        span.failed("TimedOut");
        kill();
        return CommandException.timedOut(command, limit, said());
    }

    private CommandException cancelled() {
        span.failed("Cancelled");
        kill();
        Thread.currentThread().interrupt();
        return CommandException.cancelled(command, said());
    }

    /** What the caller hears of an answer that could not be read. */
    private RuntimeException refused(final Throwable why) {
        span.failed("OutputRefused");
        if (why instanceof RuntimeException reader) {
            return reader;
        }
        if (why instanceof Error error) {
            throw error;
        }
        // A program that ended says itself why, and its pipes end a moment before it does.
        if (why instanceof EOFException) {
            await(GRACE);
        }
        if (!process.isAlive() && process.exitValue() != 0) {
            return new CommandException(
                    command,
                    judging.apply(new CommandResult(command, process.exitValue(), "", said())));
        }
        return new CommandException(command, why, said());
    }

    @Override
    public CommandResult finish() {
        closeInput();
        if (ask(NOTHING, java.io.InputStream::read) != -1) {
            span.failed("OutputRefused");
            end();
            throw new CommandException(command, new IOException("it said more than was read"));
        }
        try {
            if (!process.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS)) {
                throw timedOut();
            }
            return judging.apply(new CommandResult(command, process.exitValue(), "", said()));
        } catch (final InterruptedException ex) {
            throw cancelled();
        } finally {
            end();
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        // The end of its input tells a program that answers questions to end.
        closeInput();
        await(GRACE);
        end();
    }

    private void end() {
        if (closed) {
            return;
        }
        closed = true;
        kill();
        closeInput();
        if (!process.isAlive()) {
            span.ended(process.exitValue());
        }
        span.close();
    }

    private void kill() {
        if (process.isAlive()) {
            ProcessCommandRunner.end(process);
            await(GRACE);
        }
    }

    private void closeInput() {
        try {
            process.getOutputStream().close();
        } catch (final IOException ex) {
            // The program closed its end first.
        }
    }

    /** Waits for the program's end; an interruption meanwhile is kept for the caller. */
    private void await(final Duration most) {
        final long until = System.nanoTime() + most.toNanos();
        boolean interrupted = false;
        while (process.isAlive()) {
            try {
                if (!process.waitFor(until - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                    break;
                }
            } catch (final InterruptedException ex) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private String said() {
        try {
            errorThread.join(GRACE);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        return errors.text();
    }
}
