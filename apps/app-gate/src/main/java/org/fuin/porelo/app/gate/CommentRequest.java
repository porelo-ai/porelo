package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Comment} asks.
 *
 * <p>The anchor's fields are read by their types alone: the review's own check answers a side or a
 * line it cannot use with its own refusal once the push is found.
 *
 * @param project The project's name.
 * @param repository The repository.
 * @param name The waiting push.
 * @param commit The commit the caller reviewed, as sent.
 * @param path The file's path.
 * @param side The side, as sent.
 * @param startLine The first line.
 * @param endLine The last line, read as the first is.
 * @param text What the comment says.
 * @param replacement The lines proposed in their place, "" included, or {@code null} when the call
 *     sent none.
 * @param id The retry id as sent, "" included, or {@code null} when the call sent none.
 */
public record CommentRequest(
        String project,
        String repository,
        String name,
        String commit,
        String path,
        String side,
        int startLine,
        int endLine,
        String text,
        @Nullable String replacement,
        @Nullable String id)
        implements WaitingPushNaming {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming the first field that is missing or of another type.
     */
    public static CommentRequest from(final Map<String, Object> fields) {
        final String replacement = RequestFields.optionalText(fields, "replacement");
        final String id = RequestFields.optionalText(fields, "id");
        return new CommentRequest(
                RequestFields.text(fields, "project"),
                RequestFields.text(fields, "repository"),
                RequestFields.text(fields, "name"),
                RequestFields.text(fields, "commit"),
                RequestFields.text(fields, "path"),
                RequestFields.text(fields, "side"),
                RequestFields.wholeInt(fields, "startLine"),
                RequestFields.wholeInt(fields, "endLine"),
                RequestFields.text(fields, "text"),
                replacement,
                id);
    }

    /**
     * Returns the retry id the comment is kept under.
     *
     * @return It, or {@code null} when the call named none, as an empty one names none.
     */
    public @Nullable String retry() {
        return id == null || id.isEmpty() ? null : id;
    }
}
