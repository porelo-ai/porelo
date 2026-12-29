package org.fuin.porelo.app.task;

import org.fuin.porelo.app.model.StartSteps;
import org.jspecify.annotations.Nullable;

/**
 * What the agent's run asks of the launch it belongs to: what the launch settled and keeps while it
 * runs, and the parts of it that stay with the launch. Narrow on purpose: the run never reaches the
 * launch itself, and reads and writes what is shared live, since the request changes during a run
 * in an existing task.
 */
interface AgentRunPorts {

    /**
     * Where the start's stages are kept.
     *
     * @return The steps.
     */
    StartSteps steps();

    /**
     * Returns what the launch starts, as it stands now.
     *
     * @return The request.
     */
    LaunchRequest request();

    /**
     * Replaces what the launch starts.
     *
     * @param request The new request.
     */
    void request(LaunchRequest request);

    /**
     * Returns what an unattended task's agent runs with when the request has no prompt.
     *
     * @return The prompt, or {@code null}.
     */
    @Nullable String inboxPrompt();

    /**
     * Keeps what an unattended task's agent runs with when the request has no prompt.
     *
     * @param prompt The prompt, or {@code null}.
     */
    void inboxPrompt(@Nullable String prompt);

    /**
     * Returns the model the run asks the agent for.
     *
     * @return The model, or {@code null} for the agent's own.
     */
    @Nullable String runModel();

    /**
     * Returns the effort the run asks the agent for.
     *
     * @return The effort, or {@code null} for the agent's own.
     */
    @Nullable String runEffort();

    /**
     * Returns the most subagents the task's agent may run at the same time.
     *
     * @return The number.
     */
    int subagents();

    /**
     * Keeps what a task's record settled for its runs.
     *
     * @param subagents The most subagents at the same time.
     * @param model The model, or {@code null}.
     * @param effort The effort, or {@code null}.
     */
    void profiled(int subagents, @Nullable String model, @Nullable String effort);

    /**
     * Says whether a run of a task from its inbox keeps the limit its start recorded.
     *
     * @return {@code true} when it does.
     */
    boolean recordedLimit();

    /**
     * Returns what is called each time a run begins.
     *
     * @return The action.
     */
    Runnable runBegins();

    /**
     * Says whether the last run was left open because the machine goes down.
     *
     * @return {@code true} when it was.
     */
    boolean leftOpen();

    /**
     * Keeps whether the last run was left open because the machine goes down.
     *
     * @param leftOpen {@code true} when it was.
     */
    void leftOpen(boolean leftOpen);

    /**
     * Returns the last run whose clean-up is still to come.
     *
     * @return The run, or {@code null}.
     */
    @Nullable String uncleaned();

    /**
     * Keeps the last run whose clean-up is still to come.
     *
     * @param run The run, or {@code null}.
     */
    void uncleaned(@Nullable String run);

    /**
     * Says whether the last clean-up left something running, or failed.
     *
     * @return {@code true} when it did.
     */
    boolean cleanUpFailed();

    /** Keeps that the start handed its task over long ago. */
    void handOver();

    /**
     * Reads the account's holds on starts.
     *
     * @return The line a refused start says, or {@code null} when nothing is held.
     */
    @Nullable String held();

    /**
     * Takes no stop of the task from here on: the run begins, and the ordinary stop ends it.
     *
     * @throws org.fuin.porelo.core.process.CalledOff When a stop called this start off before.
     */
    void settleStart();

    /** Releases the reservation of the task's name. */
    void releaseReservation();

    /**
     * Ends a run with a prompt: cleans up after it.
     *
     * @param container The task.
     * @param code The run's exit code.
     * @param notices Where the removal is said, and what survived it.
     * @return The run's code, or 70 when a run that succeeded could not be removed.
     */
    int promptEnded(String container, int code, StartNotices notices);

    /**
     * Says whether the task reads its whole project.
     *
     * @param container The task.
     * @return {@code true} when it does.
     */
    boolean reads(String container);

    /**
     * Returns what a task's start recorded.
     *
     * @param container The task's container.
     * @return The record, or {@code null} where there is none.
     */
    org.fuin.porelo.wire.@Nullable TaskProfile keptProfile(String container);
}
