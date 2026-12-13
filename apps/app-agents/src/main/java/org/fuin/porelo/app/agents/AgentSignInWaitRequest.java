package org.fuin.porelo.app.agents;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code AgentSignInWait} asks.
 *
 * @param agent The agent, as Agents names it; "" when the call named none.
 */
public record AgentSignInWaitRequest(String agent) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static AgentSignInWaitRequest from(final Map<String, Object> fields) {
        return new AgentSignInWaitRequest(RequestFields.text(fields, "agent"));
    }
}
