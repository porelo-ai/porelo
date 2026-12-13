package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code PullRequests} asks.
 *
 * @param project The project's name; "" when the call sent no string.
 */
public record PullRequestsRequest(String project) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static PullRequestsRequest from(final Map<String, Object> fields) {
        return new PullRequestsRequest(RequestFields.text(fields, "project"));
    }
}
