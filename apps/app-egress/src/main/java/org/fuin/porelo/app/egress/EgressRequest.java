package org.fuin.porelo.app.egress;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Egress} asks.
 *
 * @param project The project, by name; "" when the call named none.
 * @param repository Which of its repositories to answer for, or {@code null} for the project's own.
 * @param agent Whose grants to include, or {@code null} for the default one.
 */
public record EgressRequest(String project, @Nullable String repository, @Nullable String agent) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a repository or agent that is empty or no text reads as not sent.
     */
    public static EgressRequest from(final Map<String, Object> fields) {
        return new EgressRequest(
                RequestFields.text(fields, "project"),
                RequestFields.empty(fields, "repository"),
                RequestFields.empty(fields, "agent"));
    }
}
