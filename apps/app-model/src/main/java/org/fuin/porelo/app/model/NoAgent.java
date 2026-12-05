package org.fuin.porelo.app.model;

import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.gate.review.TaskParts;

/** An agent start refused because the task's recorded parts exclude agents. */
public final class NoAgent extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String task;

    /**
     * Creates the refusal.
     *
     * @param task The task whose start excluded agents.
     */
    public NoAgent(final String task) {
        super("NoAgent: task " + task + " was started without an agent; attach a shell");
        this.task = task;
    }

    /**
     * Returns the task whose agent start was refused.
     *
     * @return The task's container name.
     */
    public String task() {
        return task;
    }

    /**
     * Whether the task's state or durable record excludes agents.
     *
     * @param context The machine.
     * @param task The task's container name.
     * @return True only when the recorded parts say so.
     */
    public static boolean recorded(final PoreloContext context, final String task) {
        final TaskParts parts = RunPlace.recordedParts(context, task);
        return parts != null && parts.noAgent();
    }

    /**
     * Refuses any agent start in a task whose recorded parts exclude agents.
     *
     * @param context The machine.
     * @param task The task's container name.
     * @throws NoAgent When the task was started without an agent.
     */
    public static void requireAgent(final PoreloContext context, final String task) {
        if (recorded(context, task)) {
            throw new NoAgent(task);
        }
    }
}
