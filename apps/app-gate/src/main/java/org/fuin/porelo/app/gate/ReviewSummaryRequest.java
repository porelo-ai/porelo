package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code ReviewSummary} asks.
 *
 * @param project The project's name; "" when the call sent no string.
 * @param repository The repository; "" when the call sent no string.
 * @param name The waiting push; "" when the call sent no string.
 * @param commit The commit the caller reviewed, as sent; "" when the call sent no string.
 */
public record ReviewSummaryRequest(String project, String repository, String name, String commit)
        implements WaitingPushNaming {

    /**
     * Reads a call; never refuses one.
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
