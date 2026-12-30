package org.fuin.porelo.app.task;

import java.util.List;
import org.fuin.porelo.app.model.StartStep;
import org.jspecify.annotations.Nullable;

/** What a terminal that waits for a start reads of the account's records of starts. */
public interface AwaitedStarts {

    /** How far a start is. */
    enum State {
        /** Under way. */
        STARTING,
        /** It ended without its task, its process gone included. */
        FAILED,
        /** Its task is up. */
        SUCCEEDED,
        /** Somebody stopped it. */
        STOPPED
    }

    /**
     * A start under way.
     *
     * @param id The start's own id.
     * @param project Its project.
     * @param task The task's own name.
     * @param container The task's container, or {@code null} until it exists.
     */
    record Start(String id, String project, String task, @Nullable String container) {}

    /**
     * A start as its record reads now.
     *
     * @param state How far it is.
     * @param container The task's container, or {@code null} when it never existed.
     * @param step The step it is in or failed in, or {@code null} before any.
     * @param cause Why it failed, or "".
     * @param exitCode The start's exit code, or {@code null} when it is not known.
     */
    record Reading(
            State state,
            @Nullable String container,
            StartStep.@Nullable Step step,
            String cause,
            @Nullable Integer exitCode) {}

    /**
     * Returns the starts under way, the one accepted first before the others.
     *
     * @return The starts, possibly none.
     */
    List<Start> underWay();

    /**
     * Reads one start, also for some time after its end. One whose process is gone reads as {@link
     * State#FAILED}.
     *
     * @param id The start's id.
     * @return The start, or {@code null} when no record of it reads.
     */
    @Nullable Reading read(String id);
}
