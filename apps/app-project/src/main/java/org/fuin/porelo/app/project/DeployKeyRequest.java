package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of the retired {@code DeployKey} asks: only enough to name the host its refusal
 * points to.
 *
 * @param project The project's name; "" when the call named none.
 * @param repository The repository, or {@code null} for the project's own.
 * @param readOnly Read and ignored, as the contract keeps it.
 * @param new_ The contract's {@code new}, a Java keyword; read and ignored, as the contract keeps
 *     it.
 * @param upstream The repository's address, naming its host when the project is unknown; {@code
 *     null} when the call named none.
 */
public record DeployKeyRequest(
        String project,
        @Nullable String repository,
        @Nullable Boolean readOnly,
        @Nullable Boolean new_,
        @Nullable String upstream) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a repository or upstream that is empty or no string reads as {@code
     *     null}.
     */
    public static DeployKeyRequest from(final Map<String, Object> fields) {
        return new DeployKeyRequest(
                RequestFields.text(fields, "project"),
                RequestFields.empty(fields, "repository"),
                RequestFields.optionalFlag(fields, "readOnly"),
                RequestFields.optionalFlag(fields, "new"),
                RequestFields.empty(fields, "upstream"));
    }
}
