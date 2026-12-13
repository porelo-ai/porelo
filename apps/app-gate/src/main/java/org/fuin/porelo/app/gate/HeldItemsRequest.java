package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.gate.review.Task;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code HeldItems} asks.
 *
 * @param task The task as sent, "" included, or {@code null} when the call sent none.
 * @param cursor Where the page starts as sent, "" included, or {@code null} when the call sent
 *     none.
 */
public record HeldItemsRequest(@Nullable String task, @Nullable String cursor) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming the first field of another type, or a task that is no task's name.
     */
    public static HeldItemsRequest from(final Map<String, Object> fields) {
        final String task = RequestFields.optionalText(fields, "task");
        if (task != null && !task.isEmpty() && !task.matches(Task.NAME)) {
            throw new BadRequest("task");
        }
        return new HeldItemsRequest(task, RequestFields.optionalText(fields, "cursor"));
    }

    /**
     * Returns the task whose items are listed.
     *
     * @return Its name, or {@code null} for every task's, as an empty one is.
     */
    public @Nullable String listed() {
        return task == null || task.isEmpty() ? null : task;
    }

    /**
     * Returns where the page starts.
     *
     * @return The cursor, or {@code null} for the first page, as an empty one is.
     */
    public @Nullable String startingAt() {
        return cursor == null || cursor.isEmpty() ? null : cursor;
    }
}
