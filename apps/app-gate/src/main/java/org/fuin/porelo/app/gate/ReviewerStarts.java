package org.fuin.porelo.app.gate;

import java.util.List;
import org.fuin.porelo.gate.review.Right;
import org.jspecify.annotations.Nullable;

/**
 * Runs the task that reviews a pull request.
 *
 * <p>Plugged in by the binary: a task is started by the task's area, which this one does not depend
 * on.
 */
@FunctionalInterface
public interface ReviewerStarts {

    /**
     * Runs the task and waits for its end.
     *
     * @param review What is started.
     * @return The start's exit code.
     */
    int run(Review review);

    /**
     * One review.
     *
     * @param task The task's name.
     * @param pullRequest The pull request's address.
     * @param rights The rights a new task is given, or {@code null} for a task that is run again
     *     and keeps the ones it has.
     * @param online Whether a new task is online.
     * @param agent The agent, or {@code null} for the one a start takes.
     * @param added What the person adds to the prompt every review is given, or {@code null}.
     */
    record Review(
            String task,
            String pullRequest,
            @Nullable List<Right> rights,
            boolean online,
            @Nullable String agent,
            @Nullable String added) {}
}
