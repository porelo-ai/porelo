package org.fuin.porelo.app.agents;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code AgentSignInStart} asks.
 *
 * @param agent The agent, as Agents names it; "" when the call named none.
 * @param force Whether to sign in although this machine's agent directory holds a sign-in.
 * @param remote Whether the person reaches this machine from another one.
 */
public record AgentSignInStartRequest(
        String agent, @Nullable Boolean force, @Nullable Boolean remote) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a force or remote that is not a boolean reads as {@code null}.
     */
    public static AgentSignInStartRequest from(final Map<String, Object> fields) {
        return new AgentSignInStartRequest(
                RequestFields.text(fields, "agent"),
                RequestFields.optionalFlag(fields, "force"),
                RequestFields.optionalFlag(fields, "remote"));
    }

    /**
     * Whether the call forces the sign-in.
     *
     * @return True only for a force sent as {@code true}.
     */
    public boolean forced() {
        return Boolean.TRUE.equals(force);
    }

    /**
     * Whether the call comes from another machine.
     *
     * @return True only for a remote sent as {@code true}.
     */
    public boolean fromElsewhere() {
        return Boolean.TRUE.equals(remote);
    }
}
