package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Reply} asks.
 *
 * @param project The project's name; "" when the call sent no string.
 * @param repository The repository; "" when the call sent no string.
 * @param name The waiting push; "" when the call sent no string.
 * @param commit The commit the caller reviewed, as sent; "" when the call sent no string.
 * @param thread The thread answered; "" when the call sent no string.
 * @param text What the reply says; "" when the call sent no string.
 * @param id The retry id as sent, "" included, or {@code null} when the call sent none.
 */
public record ReplyRequest(
        String project,
        String repository,
        String name,
        String commit,
        String thread,
        String text,
        @Nullable String id)
        implements WaitingPushNaming {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming an id sent as no string.
     */
    public static ReplyRequest from(final Map<String, Object> fields) {
        final String id = RequestFields.textOrNothing(fields, "id");
        return new ReplyRequest(
                RequestFields.text(fields, "project"),
                RequestFields.text(fields, "repository"),
                RequestFields.text(fields, "name"),
                RequestFields.text(fields, "commit"),
                RequestFields.text(fields, "thread"),
                RequestFields.text(fields, "text"),
                id);
    }

    /**
     * Returns the retry id the reply is kept under.
     *
     * @return It, or {@code null} when the call named none, as an empty one names none.
     */
    public @Nullable String retry() {
        return id == null || id.isEmpty() ? null : id;
    }
}
