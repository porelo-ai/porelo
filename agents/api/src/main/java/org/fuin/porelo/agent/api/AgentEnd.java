package org.fuin.porelo.agent.api;

import org.jspecify.annotations.Nullable;

/**
 * How an agent's run ended, as the agent reads its own last event.
 *
 * <p>The agent reads it, not Porelo: each agent ends its output its own way - one with a result
 * line, another with an end event whose last message carries the reason - and Porelo stays free of
 * any agent's shape.
 *
 * @param finished Whether the prompt was answered to its end.
 * @param error Empty when finished; otherwise the text as the agent or its provider gave it.
 * @param source Whose the error is: {@code provider} or {@code agent}.
 * @param status The provider's HTTP status, when the provider refused.
 */
public record AgentEnd(boolean finished, String error, String source, @Nullable Integer status) {

    /** The error was the provider's. */
    public static final String PROVIDER = "provider";

    /** The error was the agent's own. */
    public static final String AGENT = "agent";
}
