package org.fuin.porelo.app.gate;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code VerifyCommitSignature} asks, read leniently: the commit is judged whole,
 * its size and encoding too, before the signers are, so whether a field is malformed is said by
 * {@link #malformed} only where the method judges it.
 *
 * @param commit The commit object, base64 as sent; "" when the call sent no string.
 * @param allowedSigners The allowed-signers lines; empty when the call sent no list.
 */
public record VerifyCommitSignatureRequest(String commit, List<String> allowedSigners) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static VerifyCommitSignatureRequest from(final Map<String, Object> fields) {
        return new VerifyCommitSignatureRequest(
                RequestFields.text(fields, "commit"),
                RequestFields.strings(fields, "allowedSigners"));
    }

    /**
     * Names the call's first malformed field: a commit that is no string or empty, then signers
     * that are no list of strings.
     *
     * @param fields What the call carried.
     * @return The refusal, or {@code null} for a call whose fields have their types.
     */
    public static @Nullable BadRequest malformed(final Map<String, Object> fields) {
        if (!(fields.get("commit") instanceof String commit) || commit.isEmpty()) {
            return new BadRequest("commit");
        }
        if (!(fields.get("allowedSigners") instanceof List<?> signers)
                || !signers.stream().allMatch(String.class::isInstance)) {
            return new BadRequest("allowedSigners");
        }
        return null;
    }
}
