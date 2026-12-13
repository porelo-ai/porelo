package org.fuin.porelo.app.task;

import java.util.Base64;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code HandIn} asks.
 *
 * @param task The task.
 * @param name The file's name.
 * @param bytes The whole file's size.
 * @param sha256 The whole file's digest.
 * @param offset Where this part begins.
 * @param part This part's bytes in base64.
 */
public record HandInRequest(
        String task, String name, long bytes, String sha256, long offset, String part) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming the first field that is missing or of another type, or a part that
     *     is no base64.
     */
    public static HandInRequest from(final Map<String, Object> fields) {
        final HandInRequest read =
                new HandInRequest(
                        RequestFields.text(fields, "task"),
                        RequestFields.text(fields, "name"),
                        RequestFields.number(fields, "bytes"),
                        RequestFields.text(fields, "sha256"),
                        RequestFields.number(fields, "offset"),
                        RequestFields.text(fields, "part"));
        // Its bytes judged once every field is read: a field of another type is named first.
        try {
            read.decoded();
        } catch (final IllegalArgumentException notBase64) {
            throw new BadRequest("part");
        }
        return read;
    }

    /**
     * Returns this part's bytes.
     *
     * @return Them; {@link #from} has checked that they decode.
     */
    public byte[] decoded() {
        return Base64.getDecoder().decode(part);
    }
}
