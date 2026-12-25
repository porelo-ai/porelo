package org.fuin.porelo.app.task;

import java.util.function.Predicate;
import java.util.function.Supplier;
import org.fuin.porelo.core.process.StepLog;
import org.jspecify.annotations.Nullable;

/**
 * Writes the parts of a check before a start to the step log. A start makes some of the same checks
 * inside its own steps, whose lines hold them already, so it uses {@link #UNWRITTEN}.
 */
enum CheckParts {
    /** Each part has its two lines. */
    WRITTEN,
    /** No part has a line. */
    UNWRITTEN;

    /**
     * Does one part.
     *
     * @param <T> What it answers.
     * @param name Which part.
     * @param part Does it.
     * @param well Whether its answer means it went well.
     * @return Its answer.
     */
    <T extends @Nullable Object> T part(
            final StepLog.Name name, final Supplier<T> part, final Predicate<T> well) {
        if (this == UNWRITTEN) {
            return part.get();
        }
        final StepLog.Step step = StepLog.current().started(name, () -> null);
        try {
            final T answer = part.get();
            step.ended(well.test(answer) ? StepLog.Result.OK : StepLog.Result.FAILED);
            return answer;
        } catch (final RuntimeException | Error ex) {
            step.ended(calledOff(ex) ? StepLog.Result.CANCELED : StepLog.Result.FAILED);
            throw ex;
        }
    }

    private static boolean calledOff(final Throwable failure) {
        for (Throwable each = failure; each != null; each = each.getCause()) {
            if (each instanceof InterruptedException) {
                return true;
            }
        }
        return Thread.currentThread().isInterrupted();
    }
}
