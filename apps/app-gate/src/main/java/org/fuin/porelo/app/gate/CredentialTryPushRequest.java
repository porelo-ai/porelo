package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code CredentialTryPush} asks.
 *
 * @param project The project's name; "" when the call sent no string.
 * @param repository The repository, or {@code null} when the call sent no string.
 * @param refspec What the trial push would push; "" when the call sent no string.
 * @param source Where the key comes from, AGENT or FILE as sent; "" when the call sent no string.
 * @param id The key; "" when the call sent no string.
 */
public record CredentialTryPushRequest(
        String project, @Nullable String repository, String refspec, String source, String id) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static CredentialTryPushRequest from(final Map<String, Object> fields) {
        return new CredentialTryPushRequest(
                RequestFields.text(fields, "project"),
                RequestFields.optionalText(fields, "repository"),
                RequestFields.text(fields, "refspec"),
                RequestFields.text(fields, "source"),
                RequestFields.text(fields, "id"));
    }

    /**
     * Returns the repository as the gate is opened for it.
     *
     * @return Its name, "" for the project's own.
     */
    public String repositoryName() {
        return repository == null ? "" : repository;
    }
}
