package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code ReviewSummary} asks.
 *
 * @param project The project's name.
 * @param repository The repository.
 * @param name The waiting push.
 * @param commit The commit the caller reviewed, as sent.
 */
public record ReviewSummaryRequest(String project, String repository, String name, String commit)
        implements WaitingPushNaming {

    /**
     * Reads a call, refusing a field that is missing or of another type.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static ReviewSummaryRequest from(final Map<String, Object> fields) {
        return new ReviewSummaryRequest(
                RequestFields.text(fields, "project"),
                RequestFields.text(fields, "repository"),
                RequestFields.text(fields, "name"),
                RequestFields.text(fields, "commit"));
    }
}
