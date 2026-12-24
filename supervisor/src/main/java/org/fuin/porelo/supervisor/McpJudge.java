package org.fuin.porelo.supervisor;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Decides about each message between a task and an MCP server outside of Porelo: the place of a
 * task's grant for that server.
 */
public interface McpJudge {

    /** Passes everything on. */
    McpJudge PASS =
            new McpJudge() {
                @Override
                public Decision fromTask(final McpMessage message) {
                    return new Pass();
                }

                @Override
                public Decision fromServer(
                        final McpMessage message, final @Nullable McpMessage asked) {
                    return new Pass();
                }
            };

    /** What becomes of a message. */
    sealed interface Decision {}

    /** It goes on, byte for byte. */
    record Pass() implements Decision {}

    /**
     * It does not go on, and the task gets a JSON-RPC error for the id it carries: a request's own,
     * or the one an answer was for. A message without an id, or a request of the server, is
     * dropped.
     *
     * @param code The error's code.
     * @param message What the task is told.
     */
    record Refuse(int code, String message) implements Decision {}

    /**
     * An answer of the server goes on with another result, such as a list that was cut.
     *
     * @param result The result.
     */
    record Replace(Map<?, ?> result) implements Decision {}

    /** It does not go on and nobody is told. */
    record Drop() implements Decision {}

    /**
     * A request of the server does not reach the task: the gateway answers the server itself with a
     * JSON-RPC error, so it does not wait.
     *
     * @param code The error's code.
     * @param message What the server is told.
     */
    record Answer(int code, String message) implements Decision {}

    /**
     * Returns this judge for the messages of one body or event: what it reads elsewhere it reads
     * once for them, so a batch of many is no work without end.
     *
     * @return The judge.
     */
    default McpJudge reading() {
        return this;
    }

    /**
     * Decides about a message the task sends.
     *
     * @param message The message.
     * @return {@link Pass}, {@link Refuse} or {@link Drop}.
     */
    Decision fromTask(McpMessage message);

    /**
     * Tells whether what the judge goes by holds a tool by its exact name, not by a pattern.
     *
     * @param tool The tool's name.
     * @return Whether it does.
     */
    default boolean names(final String tool) {
        return false;
    }

    /**
     * Decides about a message the server sends.
     *
     * @param message The message.
     * @param asked The request it answers, when this exchange carried it.
     * @return The decision; {@link Replace} for an answer alone.
     */
    Decision fromServer(McpMessage message, @Nullable McpMessage asked);
}
