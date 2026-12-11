package org.fuin.porelo.supervisor;

import java.util.List;
import org.fuin.porelo.agent.api.AnswerUsage;
import org.jspecify.annotations.Nullable;

/**
 * Reads one observed answer's usage; the task's agent adapter, behind a call that may fail.
 *
 * <p>The proxy knows no provider's format. It frames what it saw and asks, off the relay path.
 */
@FunctionalInterface
public interface UsageReader {

    /**
     * Reads one answer.
     *
     * @param target The request's path and query.
     * @param request The request body as sent upstream, decoded.
     * @param stream Whether the answer was an event stream.
     * @param events The event blocks in order, or one element holding the whole body.
     * @param status The answer's HTTP status as the provider sent it.
     * @param headers The answer's headers the agent's definition declares, by lower case name.
     * @return The usage, or {@code null} when the answer is none the reader reads.
     * @throws RuntimeException When the reader cannot answer; the usage is then recorded as
     *     unknown.
     */
    @Nullable AnswerUsage read(
            String target,
            String request,
            boolean stream,
            List<String> events,
            int status,
            java.util.Map<String, String> headers);
}
