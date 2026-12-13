package org.fuin.porelo.app.task;

import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Reports} asks.
 *
 * @param task A task's name, a removed one's too.
 * @param after The number after which to answer, never below 0; {@code null} for every report.
 */
public record ReportsRequest(String task, @Nullable Long after) {

    /**
     * Reads a call, refusing in the order: a field it does not take, task, after.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest For the first of these that is wrong.
     */
    public static ReportsRequest from(final Map<String, Object> fields) {
        RequestFields.onlyKnown(fields, Set.of("task", "after"));
        final String task = ShownRequest.named(fields);
        final Long after = RequestFields.optionalNumber(fields, "after");
        if (after != null && after < 0) {
            throw new BadRequest("after");
        }
        return new ReportsRequest(task, after);
    }

    /**
     * Returns the number after which to answer.
     *
     * @return It, 0 when the call sent none.
     */
    public long afterOrStart() {
        return after == null ? 0 : after;
    }
}
