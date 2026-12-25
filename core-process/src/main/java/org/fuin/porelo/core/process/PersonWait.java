package org.fuin.porelo.core.process;

import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * One wait for a person's answer in the step log: a line before the question is shown and one when
 * the wait is over, however it is.
 *
 * <p>It is told that an answer came or that none did, never the question or the answer. Closing a
 * wait nobody said the end of ends it as failed, or as canceled where the thread was interrupted.
 */
public final class PersonWait implements AutoCloseable {

    /** Names the task of the start this thread runs, while it runs one. */
    private static final ThreadLocal<@Nullable Supplier<@Nullable String>> START =
            new ThreadLocal<>();

    private static final Supplier<@Nullable String> NO_TASK = () -> null;

    /** Puts one question to a person and takes the answer. */
    @FunctionalInterface
    public interface Question<T, E extends Exception> {

        /**
         * Shows the question and waits.
         *
         * @return The answer, or {@code null} when none came.
         * @throws E When the answer cannot be read.
         */
        @Nullable T ask() throws E;
    }

    /** A start whose questions name its task, until it is closed. */
    @FunctionalInterface
    public interface Within extends AutoCloseable {

        /** Puts back what this thread's questions named before. */
        @Override
        void close();
    }

    private final StepLog.Step step;

    private PersonWait(final StepLog.Step step) {
        this.step = step;
    }

    /**
     * Has the questions this thread asks name a start's task, until the answer is closed.
     *
     * @param task Names the task, or answers {@code null} while no name is known.
     * @return To be closed by the same thread, however the start ends.
     */
    public static Within start(final Supplier<@Nullable String> task) {
        final Supplier<@Nullable String> before = START.get();
        START.set(task);
        return () -> {
            if (before == null) {
                START.remove();
            } else {
                START.set(before);
            }
        };
    }

    /**
     * Begins a wait, before its question is shown. Its task is that of the start this thread runs,
     * if it runs one.
     *
     * @param name What is waited for.
     * @return The wait, to be closed.
     */
    public static PersonWait begun(final StepLog.Name name) {
        final Supplier<@Nullable String> task = START.get();
        return begun(name, task == null ? NO_TASK : task);
    }

    /**
     * Begins a wait about one task, before its question is shown.
     *
     * @param name What is waited for.
     * @param task Names the task.
     * @return The wait, to be closed.
     */
    public static PersonWait begun(final StepLog.Name name, final Supplier<@Nullable String> task) {
        return new PersonWait(StepLog.current().started(name, task));
    }

    /**
     * Asks a question whose answer is {@code null} when none came.
     *
     * @param <T> The answer.
     * @param <E> What reading it can end in.
     * @param name What is waited for.
     * @param question Shows it and waits.
     * @return The answer, as it came.
     * @throws E As the question does.
     */
    public static <T, E extends Exception> @Nullable T asked(
            final StepLog.Name name, final Question<T, E> question) throws E {
        return asked(begun(name), question);
    }

    /**
     * Asks a question about one task, whose answer is {@code null} when none came.
     *
     * @param <T> The answer.
     * @param <E> What reading it can end in.
     * @param name What is waited for.
     * @param task Names the task.
     * @param question Shows it and waits.
     * @return The answer, as it came.
     * @throws E As the question does.
     */
    public static <T, E extends Exception> @Nullable T asked(
            final StepLog.Name name,
            final Supplier<@Nullable String> task,
            final Question<T, E> question)
            throws E {
        return asked(begun(name, task), question);
    }

    private static <T, E extends Exception> @Nullable T asked(
            final PersonWait begun, final Question<T, E> question) throws E {
        try (PersonWait wait = begun) {
            final @Nullable T answer = question.ask();
            if (answer == null) {
                wait.unanswered();
            } else {
                wait.answered();
            }
            return answer;
        }
    }

    /** Ends the wait: an answer came, whatever it was. */
    public void answered() {
        step.ended(StepLog.Result.OK);
    }

    /** Ends the wait: no answer came, for the time was over, nobody was there or it was ended. */
    public void unanswered() {
        step.ended(StepLog.Result.CANCELED);
    }

    /** Ends the wait: it broke, on an interrupted thread too. */
    public void failed() {
        step.ended(StepLog.Result.FAILED);
    }

    /** Ends the wait where nothing said its end. */
    @Override
    public void close() {
        step.ended(
                Thread.currentThread().isInterrupted()
                        ? StepLog.Result.CANCELED
                        : StepLog.Result.FAILED);
    }
}
