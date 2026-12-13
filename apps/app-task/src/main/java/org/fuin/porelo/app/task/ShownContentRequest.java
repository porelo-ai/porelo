package org.fuin.porelo.app.task;

import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code ShownContent} asks.
 *
 * @param task A task's name, a removed one's too.
 * @param number The kept picture's number.
 * @param offset Where in its bytes to begin, never below 0; {@code null} for its start.
 */
public record ShownContentRequest(String task, long number, @Nullable Long offset) {

    /**
     * Reads a call, refusing in the order: a field it does not take, task, number, offset.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest For the first of these that is wrong.
     */
    public static ShownContentRequest from(final Map<String, Object> fields) {
        RequestFields.onlyKnown(fields, Set.of("task", "number", "offset"));
        final String task = ShownRequest.named(fields);
        final long number = RequestFields.number(fields, "number");
        final Long offset = RequestFields.optionalNumber(fields, "offset");
        if (offset != null && offset < 0) {
            throw new BadRequest("offset");
        }
        return new ShownContentRequest(task, number, offset);
    }

    /**
     * Returns where to begin.
     *
     * @return The offset, 0 when the call sent none.
     */
    public long start() {
        return offset == null ? 0 : offset;
    }
}
