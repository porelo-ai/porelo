package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.wire.varlink.VarlinkNumbers;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Comment} asks.
 *
 * <p>The anchor's fields are read leniently: the review's own check answers a side or a line it
 * cannot use with its own refusal once the push is found, never as a malformed call.
 *
 * @param project The project's name; "" when the call sent no string.
 * @param repository The repository; "" when the call sent no string.
 * @param name The waiting push; "" when the call sent no string.
 * @param commit The commit the caller reviewed, as sent; "" when the call sent no string.
 * @param path The file's path; "" when the call sent no string.
 * @param side The side, as sent; "" when the call sent no string.
 * @param startLine The first line; 0, which no line is, when the call sent no whole number within
 *     an int.
 * @param endLine The last line, read as the first is.
 * @param text What the comment says; "" when the call sent no string.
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
     * @throws BadRequest Naming, in this order, a replacement or an id sent as no string.
     */
    public static CommentRequest from(final Map<String, Object> fields) {
        final String replacement = RequestFields.textOrNothing(fields, "replacement");
        final String id = RequestFields.textOrNothing(fields, "id");
        return new CommentRequest(
                RequestFields.text(fields, "project"),
                RequestFields.text(fields, "repository"),
                RequestFields.text(fields, "name"),
                RequestFields.text(fields, "commit"),
                RequestFields.text(fields, "path"),
                RequestFields.text(fields, "side"),
                VarlinkNumbers.wholeInt(fields.get("startLine")).orElse(0),
                VarlinkNumbers.wholeInt(fields.get("endLine")).orElse(0),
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
