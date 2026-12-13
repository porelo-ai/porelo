package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code WatchPullRequests} asks.
 *
 * @param project The project's name; "" when the call sent no string.
 */
public record WatchPullRequestsRequest(String project) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static WatchPullRequestsRequest from(final Map<String, Object> fields) {
        return new WatchPullRequestsRequest(RequestFields.text(fields, "project"));
    }
}
