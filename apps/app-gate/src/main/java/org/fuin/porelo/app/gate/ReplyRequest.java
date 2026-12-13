package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Reply} asks.
 *
 * @param project The project's name.
 * @param repository The repository.
 * @param name The waiting push.
 * @param commit The commit the caller reviewed, as sent.
 * @param thread The thread answered.
 * @param text What the reply says.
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
     * @throws BadRequest Naming the first field that is missing or of another type.
     */
    public static ReplyRequest from(final Map<String, Object> fields) {
        final String id = RequestFields.optionalText(fields, "id");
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
