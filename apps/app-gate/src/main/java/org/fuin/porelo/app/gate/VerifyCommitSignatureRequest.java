package org.fuin.porelo.app.gate;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code VerifyCommitSignature} asks.
 *
 * @param commit The commit object, base64 as sent.
 * @param allowedSigners The allowed-signers lines.
 */
public record VerifyCommitSignatureRequest(String commit, List<String> allowedSigners) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming the first field that is missing or of another type.
     */
    public static VerifyCommitSignatureRequest from(final Map<String, Object> fields) {
        return new VerifyCommitSignatureRequest(
                RequestFields.text(fields, "commit"),
                RequestFields.strings(fields, "allowedSigners"));
    }
}
