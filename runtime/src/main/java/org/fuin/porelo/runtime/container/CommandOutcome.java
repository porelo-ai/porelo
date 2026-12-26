package org.fuin.porelo.runtime.container;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/** What became of a command in a task's container, as far as its runtime can say. */
public sealed interface CommandOutcome {

    /**
     * The command ended by itself, or was ended, in a task that went on.
     *
     * @param code Its exit code.
     */
    record Ended(int code) implements CommandOutcome {}

    /**
     * The whole task is gone, and the command with it.
     *
     * @param code What the command's client answered, which says nothing of the command.
     */
    record TaskGone(int code) implements CommandOutcome {}

    /**
     * Nobody can say: the command may go on.
     *
     * @param code What the command's client answered, which says nothing of the command.
     * @param why What is not known, for a person.
     */
    record Unknown(int code, String why) implements CommandOutcome {}

    /**
     * Returns what was answered, whoever it is about.
     *
     * @return The code.
     */
    int code();

    /**
     * Whether the command ended well.
     *
     * @return {@code true} only for a command known to have ended with 0.
     */
    default boolean done() {
        return this instanceof Ended ended && ended.code() == 0;
    }

    /**
     * Says why there is no end of the command to read.
     *
     * @return Why, for a person, or {@code null} for a command that ended.
     */
    default @Nullable String notEnded() {
        return switch (this) {
            case Ended ended -> null;
            case TaskGone gone -> "the task is gone";
            case Unknown unknown -> unknown.why();
        };
    }

    /** What podman answers for a failure of its own, and from 128 up for a signal's. */
    int CLIENT_FAILED = 125;

    /** What a client ended by a signal it handles answers, its command going on in the task. */
    int CLIENT_INTERRUPTED = 1;

    /**
     * Whether an exit code may be the client's instead of the command's. 126 and 127 are the
     * runtime's own too, but say that the command could not be run.
     *
     * @param code The code.
     * @return Whether it may be.
     */
    static boolean mayBeTheClients(final int code) {
        return code == CLIENT_FAILED || code >= 128;
    }

    /**
     * Whether a run's exit code may be its client's, ended by a signal it handles among them.
     *
     * @param code The code.
     * @return Whether it may be.
     */
    static boolean mayBeARunsClients(final int code) {
        return code == CLIENT_INTERRUPTED || mayBeTheClients(code);
    }

    /**
     * Reads what became of a command nobody watches in the task: its code is the command's own
     * unless it may be the client's.
     *
     * @param code What its client answered.
     * @param task Asks whether the same run of the task goes on; asked only where the code leaves
     *     it open.
     * @return The outcome.
     */
    static CommandOutcome of(final int code, final Supplier<RunAnswer> task) {
        return mayBeTheClients(code) ? asked(code, task.get(), () -> true) : new Ended(code);
    }

    /**
     * Reads what became of a run's command, which the task's processes show.
     *
     * @param code What its client answered.
     * @param task Asks whether the same run of the task goes on; asked only where the code leaves
     *     it open.
     * @param mayRun Asks whether the command may still run in the task; asked only while the task
     *     goes on.
     * @return The outcome.
     */
    static CommandOutcome ofRun(
            final int code, final Supplier<RunAnswer> task, final BooleanSupplier mayRun) {
        if (code == CLIENT_INTERRUPTED) {
            // A task that is gone never gives this code, so there it is the command's own.
            return task.get() == RunAnswer.ENDED
                    ? new Ended(code)
                    : asked(code, RunAnswer.RUNS, mayRun);
        }
        return mayBeTheClients(code) ? asked(code, task.get(), mayRun) : new Ended(code);
    }

    private static CommandOutcome asked(
            final int code, final RunAnswer task, final BooleanSupplier mayRun) {
        return switch (task) {
            case ENDED -> new TaskGone(code);
            case UNANSWERED ->
                    new Unknown(
                            code,
                            "it answered "
                                    + code
                                    + ", and whether the task still runs cannot be read");
            case RUNS ->
                    mayRun.getAsBoolean()
                            ? new Unknown(
                                    code, "it answered " + code + ", and it may go on in the task")
                            : new Ended(code);
        };
    }
}
