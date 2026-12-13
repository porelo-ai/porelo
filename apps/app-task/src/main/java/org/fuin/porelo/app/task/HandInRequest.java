package org.fuin.porelo.app.task;

import java.util.Base64;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.wire.varlink.VarlinkNumbers;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code HandIn} asks, read leniently: whether it is malformed is judged only after
 * its task is found running, by {@link #malformed}.
 *
 * @param task The task; "" when the call sent no string.
 * @param name The file's name; "" when the call sent no string.
 * @param bytes The whole file's size; 0 when the call sent no whole number.
 * @param sha256 The whole file's digest; "" when the call sent no string.
 * @param offset Where this part begins; 0 when the call sent no whole number.
 * @param part This part's bytes in base64; "" when the call sent no string.
 */
public record HandInRequest(
        String task, String name, long bytes, String sha256, long offset, String part) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static HandInRequest from(final Map<String, Object> fields) {
        return new HandInRequest(
                RequestFields.text(fields, "task"),
                RequestFields.text(fields, "name"),
                VarlinkNumbers.whole(fields.get("bytes")).orElse(0),
                RequestFields.text(fields, "sha256"),
                VarlinkNumbers.whole(fields.get("offset")).orElse(0),
                RequestFields.text(fields, "part"));
    }

    /**
     * Names the call's first malformed field, in the order part, bytes, offset.
     *
     * @param fields What the call carried.
     * @return The refusal, or {@code null} for a call that is well formed.
     */
    public static @Nullable BadRequest malformed(final Map<String, Object> fields) {
        try {
            Base64.getDecoder().decode(RequestFields.text(fields, "part"));
            RequestFields.number(fields, "bytes");
            RequestFields.number(fields, "offset");
            return null;
        } catch (final IllegalArgumentException notBase64) {
            return new BadRequest("part");
        } catch (final BadRequest bad) {
            return bad;
        }
    }

    /**
     * Returns this part's bytes.
     *
     * @return Them; call only after {@link #malformed} found the call well formed.
     */
    public byte[] decoded() {
        return Base64.getDecoder().decode(part);
    }
}
