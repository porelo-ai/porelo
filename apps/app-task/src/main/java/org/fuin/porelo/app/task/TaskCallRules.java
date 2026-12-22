package org.fuin.porelo.app.task;

import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.contracts.http.Caller;
import org.jspecify.annotations.Nullable;

/**
 * Which task and which project a call on a task's socket may name: the caller's own task or its own
 * child, and the caller's own project. Every refusal names what the call named, never what it found
 * of another task.
 */
public final class TaskCallRules {

    /** What the rules read of the machine's tasks, each read at the call. */
    public interface Tasks {

        /**
         * Looks a task up as its identity records it.
         *
         * @param task The task's name or container.
         * @param project The project it must belong to, or {@code null} for any.
         * @return What the records say.
         */
        TaskIdentities.Result lookup(String task, @Nullable String project);

        /**
         * Returns the parent a task's record names.
         *
         * @param container The task's container.
         * @return It, or {@code null} when the record names none or does not read.
         */
        @Nullable String parentOf(String container);
    }

    private final Tasks tasks;

    /**
     * Constructor.
     *
     * @param tasks What the rules read of the machine's tasks.
     */
    public TaskCallRules(final Tasks tasks) {
        this.tasks = tasks;
    }

    /**
     * Refuses a task that is not the caller's own: one whose recorded parent is another task or
     * none, or, where the caller may name itself, not the caller either. A task left out or of
     * another type is named {@code ""}, which no task is: never every task.
     *
     * @param caller The caller, as its socket established it.
     * @param task The task the call names.
     * @param itself Whether the caller may name itself.
     * @return The refusal, or {@code null} when the task is its own.
     */
    public TaskCallRefusal.@Nullable NotItsOwn own(
            final Caller.Task caller, final String task, final boolean itself) {
        final String container = caller.task();
        if (!(tasks.lookup(container, null) instanceof TaskIdentities.Found own)) {
            return new TaskCallRefusal.NotItsOwn(task, "");
        }
        if (!(tasks.lookup(task, own.identity().project()) instanceof TaskIdentities.Found found)
                || !task.equals(found.identity().container())) {
            return new TaskCallRefusal.NotItsOwn(task, "");
        }
        if (itself && task.equals(container)) {
            return null;
        }
        final String parent = tasks.parentOf(task);
        return container.equals(parent)
                ? null
                : new TaskCallRefusal.NotItsOwn(task, parent == null ? "" : parent);
    }

    /**
     * Refuses a project that is not the caller's own, spelled exactly as it is; one left out or of
     * another type is named {@code ""}.
     *
     * @param caller The caller, as its socket established it.
     * @param project The project the call names.
     * @return The refusal, or {@code null} when it is the caller's.
     */
    public static TaskCallRefusal.@Nullable ProjectNotItsOwn ownProject(
            final Caller.Task caller, final String project) {
        return caller.project().equals(project)
                ? null
                : new TaskCallRefusal.ProjectNotItsOwn(project, caller.project());
    }

    /**
     * Refuses a reading whose answer names other projects and has no row to cut by.
     *
     * @param caller The caller, as its socket established it.
     * @return The refusal, naming no project.
     */
    public static TaskCallRefusal.ProjectNotItsOwn heldWhole(final Caller.Task caller) {
        return new TaskCallRefusal.ProjectNotItsOwn("", caller.project());
    }
}
