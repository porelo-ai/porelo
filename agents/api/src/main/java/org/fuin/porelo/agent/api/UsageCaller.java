package org.fuin.porelo.agent.api;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.jspecify.annotations.Nullable;

/**
 * The connection usage questions go over, apart from every other call to the agent.
 *
 * <p>A call that fails or runs past its deadline leaves its connection unusable, so the next call
 * is made over a new one: one slow answer costs that answer, never the ones after it. Questions are
 * asked one at a time, as the agent's connection serves one question at once.
 */
final class UsageCaller implements AutoCloseable {

    private final Supplier<VarlinkClient> connect;
    private final Path executable;
    private final java.time.Duration deadline;
    private @Nullable VarlinkClient client;

    /**
     * Constructor.
     *
     * @param connect Opens a new connection to the agent.
     * @param executable The agent, as a failure names it.
     * @param deadline How long one question may take.
     */
    UsageCaller(
            final Supplier<VarlinkClient> connect,
            final Path executable,
            final java.time.Duration deadline) {
        this.connect = connect;
        this.executable = executable;
        this.deadline = deadline;
    }

    /**
     * Asks the agent to read one answer's usage.
     *
     * @param target The request's path and query.
     * @param request The request body, or empty.
     * @param stream Whether the answer was an event stream.
     * @param events The event blocks, or one element holding the whole body.
     * @param status The answer's HTTP status as the provider sent it.
     * @param headers The declared response headers, by lower case name.
     * @return The usage, or {@code null} when the agent reads no such answer.
     * @throws AgentException When the agent does not answer in time, fails or answers out of shape;
     *     the next call then uses a new connection.
     */
    synchronized @Nullable AnswerUsage read(
            final String target,
            final String request,
            final boolean stream,
            final List<String> events,
            final int status,
            final java.util.Map<String, String> headers) {
        try {
            if (client == null) {
                client = connect.get();
            }
            return InstalledAgent.readUsage(
                    client, executable, deadline, target, request, stream, events, status, headers);
        } catch (RuntimeException failed) {
            drop();
            throw failed;
        }
    }

    private void drop() {
        final VarlinkClient dead = client;
        client = null;
        if (dead != null) {
            try {
                dead.close();
            } catch (java.io.IOException ex) {
                // A connection already unusable.
            }
        }
    }

    @Override
    public synchronized void close() {
        drop();
    }
}
