package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code Peers} asks.
 *
 * @param task The task whose peers are listed; "" when the call sent no string.
 * @param project The project whose file declares them; "" when the call sent no string.
 */
public record PeersRequest(String task, String project) {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static PeersRequest from(final Map<String, Object> fields) {
        return new PeersRequest(
                RequestFields.text(fields, "task"), RequestFields.text(fields, "project"));
    }
}
