package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code LogArchive} asks.
 *
 * @param task The task's container name; "" when the call sent none.
 * @param withAgentOutput Whether the archive holds the agent's own output too.
 */
public record LogArchiveRequest(String task, @Nullable Boolean withAgentOutput) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a withAgentOutput that is not a boolean reads as {@code null}.
     */
    public static LogArchiveRequest from(final Map<String, Object> fields) {
        return new LogArchiveRequest(
                RequestFields.text(fields, "task"),
                RequestFields.optionalFlag(fields, "withAgentOutput"));
    }

    /**
     * Whether the archive holds the agent's output.
     *
     * @return True only for a withAgentOutput sent as {@code true}.
     */
    public boolean agentOutputAsked() {
        return Boolean.TRUE.equals(withAgentOutput);
    }
}
