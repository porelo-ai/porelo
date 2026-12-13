package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Comments} asks.
 *
 * @param project The project's name; "" when the call sent no string.
 * @param repository The repository; "" when the call sent no string.
 * @param name The waiting push; "" when the call sent no string.
 * @param cursor Where the page starts as sent, "" included, or {@code null} when the call sent
 *     none.
 */
public record CommentsRequest(
        String project, String repository, String name, @Nullable String cursor)
        implements WaitingPushNaming {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming a cursor sent as no string.
     */
    public static CommentsRequest from(final Map<String, Object> fields) {
        final String cursor = RequestFields.textOrNothing(fields, "cursor");
        return new CommentsRequest(
                RequestFields.text(fields, "project"),
                RequestFields.text(fields, "repository"),
                RequestFields.text(fields, "name"),
                cursor);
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
