package org.fuin.porelo.app.task;

import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.app.taskstate.TaskResult;

/**
 * What a call of {@code Shown} asks.
 *
 * @param task A task's name, a removed one's too; never one with a directory part.
 */
public record ShownRequest(String task) {

    /**
     * Reads a call, refusing a field it does not take before its task.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest For a field Shown does not take, or a task that is no task's name.
     */
    public static ShownRequest from(final Map<String, Object> fields) {
        RequestFields.onlyKnown(fields, Set.of("task"));
        return new ShownRequest(named(fields));
    }

    /**
     * Reads the task of a call that names one of its own or a removed task's pictures or reports.
     *
     * @param fields What the call carried.
     * @return The task's name.
     * @throws BadRequest Naming {@code task} for one that is no string or no task's name.
     */
    static String named(final Map<String, Object> fields) {
        final String task = RequestFields.text(fields, "task");
        if (!TaskResult.named(task)) {
            throw new BadRequest("task");
        }
        return task;
    }
}
