package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code Peers} asks.
 *
 * @param task The task whose peers are listed.
 * @param project The project whose file declares them.
 */
public record PeersRequest(String task, String project) {

    /**
     * Reads a call, refusing a field that is missing or of another type.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static PeersRequest from(final Map<String, Object> fields) {
        return new PeersRequest(
                RequestFields.text(fields, "task"), RequestFields.text(fields, "project"));
    }
}
